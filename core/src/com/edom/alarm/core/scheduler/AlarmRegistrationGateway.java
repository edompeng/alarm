package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;

/** Android scheduling boundary consumed by reconciliation and UI flows. */
public interface AlarmRegistrationGateway {
    Registration schedule(StoredAlarm alarm);

    default Registration schedule(StoredAlarm alarm, boolean exactAlarmAvailable) {
        return schedule(alarm);
    }

    default boolean canScheduleExactAlarms() {
        return true;
    }

    void cancel(long alarmId);

    void scheduleAdvanceNotification(StoredAlarm alarm, long triggerAtMs);

    void cancelAdvanceNotification(long alarmId);
}
