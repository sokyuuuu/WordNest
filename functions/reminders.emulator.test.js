const assert = require("node:assert/strict");
const { randomUUID } = require("node:crypto");
const { test } = require("node:test");
const { initializeApp, deleteApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { sendReminder } = require("./send-reminder");

const endpoint = process.env.FIRESTORE_EMULATOR_HOST;
if (endpoint && !/^127\.0\.0\.1:\d+$/.test(endpoint)) {
    throw new Error("Use a loopback address for the Firestore reminder tests.");
}

async function withDevice(testBody) {
    const projectId = "demo-wordnest-fb5";
    const uid = `test-${randomUUID()}`;
    const app = initializeApp({ projectId }, uid);
    const db = getFirestore(app);
    const ref = db.doc(`reminderRegistrations/${uid}/reminderDevices/emulator-device`);
    const settings = db.doc(`users/${uid}/settings/current`);
    const now = Date.parse("2026-12-01T13:00:00Z");
    try {
        await ref.set({
            token: "test-registration-token",
            timeZone: "Asia/Ho_Chi_Minh",
            hour: 20,
            minute: 0,
            registeredAt: now,
            nextReminderAt: now,
        });
        await settings.set({ reminderEnable: true, reminderTime: "20:00" });
        await testBody({ db, ref, settings, now, uid, projectId });
    } finally {
        await Promise.all([ref.delete(), settings.delete()]);
        await db.terminate();
        await deleteApp(app);
    }
}

test("transaction advances due registration and concurrent calls dispatch once",
    { skip: !endpoint, timeout: 30_000 },
    () => withDevice(async ({ db, ref, now, uid }) => {
        const due = await db.collectionGroup("reminderDevices")
            .where("nextReminderAt", "<=", now).orderBy("nextReminderAt").get();
        assert.ok(due.docs.some((doc) => doc.ref.path === ref.path));
        const sent = [];
        const send = async (message) => sent.push(message);
        await Promise.all([sendReminder(db, ref, now, send), sendReminder(db, ref, now, send)]);
        assert.equal(sent.length, 1);
        assert.equal(sent[0].data.uid, uid);
        assert.equal(sent[0].data.time, "20:00");
        assert.equal((await ref.get()).get("nextReminderAt"), Date.parse("2026-12-02T13:00:00Z"));
    }));

test("disabled reminders do not dispatch and invalid device tokens are removed",
    { skip: !endpoint, timeout: 30_000 },
    () => withDevice(async ({ db, ref, settings, now }) => {
        const original = (await ref.get()).data();
        await settings.update({ reminderEnable: false });
        await sendReminder(db, ref, now, async () => assert.fail("Disabled reminder sent"));
        assert.equal((await ref.get()).exists, false);

        await settings.update({ reminderEnable: true });
        await ref.set(original);
        let tried = 0;
        await sendReminder(db, ref, now, async () => {
            tried++;
            throw Object.assign(new Error("invalid test token"), {
                code: "messaging/registration-token-not-registered",
            });
        });
        assert.equal(tried, 1);
        assert.equal((await ref.get()).exists, false);
    }));

test("Firestore rules deny anonymous reads and writes on reminder registrations",
    { skip: !endpoint, timeout: 30_000 },
    () => withDevice(async ({ ref, projectId }) => {
        const url = `http://${endpoint}/v1/projects/${projectId}/databases/(default)/documents/${ref.path}`;
        const read = await fetch(url);
        assert.equal(read.status, 403);
        const write = await fetch(url, {
            method: "DELETE",
        });
        assert.equal(write.status, 403);
        assert.equal((await ref.get()).exists, true);
    }));
