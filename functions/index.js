const { initializeApp } = require("firebase-admin/app");
const { getFirestore } = require("firebase-admin/firestore");
const { getMessaging } = require("firebase-admin/messaging");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { warn } = require("firebase-functions/logger");
const { sendReminder } = require("./send-reminder");

initializeApp();

exports.sendStudyReminders = onSchedule({
    schedule: "every 5 minutes",
    maxInstances: 1,
}, async () => {
    const db = getFirestore();
    const now = Date.now();
    const due = await db.collectionGroup("reminderDevices")
        .where("nextReminderAt", "<=", now).orderBy("nextReminderAt").limit(250).get();
    for (let i = 0; i < due.docs.length; i += 20) {
        const outcomes = await Promise.allSettled(
            due.docs.slice(i, i + 20).map((entry) => sendReminder(db, entry.ref, now, (message) => getMessaging().send(message))),
        );
        for (const outcome of outcomes) {
            if (outcome.status === "rejected") {
                warn("Could not process study reminder", { code: outcome.reason?.code ?? "unknown" });
            }
        }
    }
});
