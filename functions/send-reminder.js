const { warn } = require("firebase-functions/logger");
const { planDelivery } = require("./reminders");

async function sendReminder(db, ref, now, send) {
    const parts = ref.path.split("/");
    if (parts.length !== 4 || parts[0] !== "reminderRegistrations") return;
    const uid = parts[1];
    const settingsRef = db.doc(`users/${uid}/settings/current`);
    const planned = await db.runTransaction(async (transaction) => {
        const device = await transaction.get(ref);
        if (!device.exists) return {};
        const settings = await transaction.get(settingsRef);
        const plan = planDelivery(device.data(), settings.data(), now, uid);
        if (plan.remove) transaction.delete(ref);
        else if (plan.update) transaction.update(ref, plan.update);
        return plan;
    });
    if (!planned.message) return;

    try {
        await send(planned.message);
    } catch (error) {
        if (error.code === "messaging/registration-token-not-registered" ||
            error.code === "messaging/invalid-registration-token") {
            await db.runTransaction(async (transaction) => {
                const current = await transaction.get(ref);
                if (current.exists && current.get("token") === planned.message.token &&
                    current.get("nextReminderAt") === planned.update.nextReminderAt) {
                    transaction.delete(ref);
                }
            });
        } else {
            warn("FCM study reminder failed", { code: error.code ?? "unknown" });
        }
    }
}

module.exports = { sendReminder };
