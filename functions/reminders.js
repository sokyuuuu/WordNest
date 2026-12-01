const { DateTime } = require("luxon");

const MAX_DELAY_MS = 5 * 60 * 1000;
const MAX_REGISTRATION_AGE_MS = 30 * 24 * 60 * 60 * 1000;

function nextReminder(now, zone, hour, minute) {
    const localNow = DateTime.fromMillis(now, { zone });
    const today = localNow.set({ hour, minute, second: 0, millisecond: 0 });
    if (today.toMillis() > now) return today.toMillis();
    return localNow.plus({ days: 1 }).set({ hour, minute, second: 0, millisecond: 0 }).toMillis();
}

function planDelivery(device, settings, now, uid) {
    const { token, timeZone, registeredAt, nextReminderAt } = device;
    if (typeof token !== "string" || typeof timeZone !== "string" ||
        !Number.isSafeInteger(registeredAt) || !Number.isSafeInteger(nextReminderAt) ||
        now - registeredAt > MAX_REGISTRATION_AGE_MS || settings?.reminderEnable === false) {
        return { remove: true };
    }

    let { hour, minute } = device;
    const accountTime = /^([01]\d|2[0-3]):([0-5]\d)$/.exec(settings?.reminderTime ?? "");
    if (accountTime) {
        hour = Number(accountTime[1]);
        minute = Number(accountTime[2]);
    }
    if (!Number.isInteger(hour) || hour < 0 || hour > 23 ||
        !Number.isInteger(minute) || minute < 0 || minute > 59) return { remove: true };
    const next = nextReminder(now, timeZone, hour, minute);
    if (!Number.isFinite(next)) return { remove: true };

    const update = { hour, minute, nextReminderAt: next };
    if (nextReminderAt > now) return {};
    if (hour !== device.hour || minute !== device.minute ||
        now - nextReminderAt >= MAX_DELAY_MS) return { update };
    const scheduled = DateTime.fromMillis(nextReminderAt, { zone: timeZone });
    return {
        update,
        message: {
            token,
            data: {
                type: "study_reminder",
                uid,
                date: scheduled.toISODate(),
                time: `${String(hour).padStart(2, "0")}:${String(minute).padStart(2, "0")}`,
            },
            android: { priority: "high", ttl: MAX_DELAY_MS - (now - nextReminderAt) },
        },
    };
}

module.exports = { planDelivery };
