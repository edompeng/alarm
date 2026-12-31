package com.edom.alarm.core.scheduler;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import com.edom.alarm.AlarmApplication;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;

/**
 * Restores derived registrations after Direct Boot (pre-unlock) and
 * credential-unlocked system lifecycle events.
 */
public class BootCompletedReceiver extends BroadcastReceiver {

    private static final String TAG = "SmartAlarm:BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        ReconcileReason reason = mapReason(action);
        if (reason == null) {
            return;
        }
        AlarmApplication application = AlarmApplication.from(context);
        application.ensureStorageMigrated();
        if (reason == ReconcileReason.EXACT_CAPABILITY_GRANTED
                && !application.capabilityEvaluator().evaluate().exactAlarmAvailable) {
            Log.i(TAG, "Ignoring exact-capability broadcast while access remains unavailable");
            return;
        }
        application.reconciler().reconcile(reason);
    }

    static ReconcileReason mapReason(String action) {
        return DirectBootStoragePolicy.mapBootAction(action);
    }
}
