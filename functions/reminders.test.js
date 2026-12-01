const assert = require("node:assert/strict");
const { test } = require("node:test");
const { planDelivery } = require("./reminders");

const due = Date.parse("2026-12-01T13:00:00Z");
const device = {
    token: "test-token",
    timeZone: "Asia/Ho_Chi_Minh",
    hour: 20,
    minute: 0,
    registeredAt: due - 60_000,
    nextReminderAt: due,
};

test("sends one local-date reminder with a five-minute TTL and advances the schedule", () => {
    const plan = planDelivery(device, { reminderEnable: true, reminderTime: "20:00" }, due, "learner");
    assert.deepEqual(plan.message.data, {
        type: "study_reminder", uid: "learner", date: "2026-12-01", time: "20:00",
    });
    assert.equal(plan.message.android.ttl, 300_000);
    assert.equal(plan.update.nextReminderAt, Date.parse("2026-12-02T13:00:00Z"));
    assert.deepEqual(planDelivery({ ...device, ...plan.update }, {}, due, "learner"), {});
});

test("removes registrations when reminders are disabled, expired, or invalid", () => {
    assert.deepEqual(planDelivery(device, { reminderEnable: false }, due, "learner"), { remove: true });
    assert.deepEqual(planDelivery({ ...device, registeredAt: 0 }, {}, due, "learner"), { remove: true });
    assert.deepEqual(planDelivery({ ...device, timeZone: "bad-zone" }, {}, due, "learner"), { remove: true });
});

test("advances using the new account setting and does not send at the old time", () => {
    const plan = planDelivery(device, { reminderTime: "21:15" }, due, "learner");
    assert.equal(plan.message, undefined);
    assert.equal(plan.update.nextReminderAt, Date.parse("2026-12-01T14:15:00Z"));
});

test("skips a reminder outside the delivery window", () => {
    const plan = planDelivery(device, {}, due + 300_000, "learner");
    assert.equal(plan.message, undefined);
    assert.equal(plan.update.nextReminderAt, Date.parse("2026-12-02T13:00:00Z"));
});

test("keeps the local hour across a daylight-saving transition", () => {
    const spring = Date.parse("2026-03-07T13:00:00Z");
    const plan = planDelivery({
        ...device, hour: 8, timeZone: "America/New_York",
        registeredAt: spring, nextReminderAt: spring,
    }, {}, spring, "learner");
    assert.equal(plan.message.data.time, "08:00");
    assert.equal(plan.update.nextReminderAt, Date.parse("2026-03-08T12:00:00Z"));
});
