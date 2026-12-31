package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.CapabilitySnapshot;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ProtectionLevel;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReason;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.ReconcileReport;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.Registration;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.RegistrationMode;
import java.util.Arrays;
import java.util.Collections;

public final class AlarmProtectionPolicyTest {
    private AlarmProtectionPolicyTest() {}

    public static void main(String[] args) {
        System.exit(AlarmDeliveryTestSupport.runSuite(
                "AlarmProtectionPolicyTest", AlarmProtectionPolicyTest::run));
    }

    private static void run() {
        CapabilitySnapshot fullCapabilities = new CapabilitySnapshot(true, true, true, 100L);
        Registration success = new Registration(
                7L, "7:1:1000", 1000L, RegistrationMode.EXACT_ALARM_CLOCK, 7,
                AlarmDeliveryPolicy.ACTION_ALARM_TRIGGER, "alarm://trigger/7", "");
        ReconcileReport complete = new ReconcileReport(
                ReconcileReason.APP_RESUME, true, Collections.singletonList(success),
                Collections.emptyList(), 100L);

        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.FULL,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities, complete, Arrays.asList(7L)),
                "all capabilities and registrations produce full protection");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.LIMITED,
                AlarmDeliveryPolicy.deriveProtection(
                        new CapabilitySnapshot(false, true, true, 100L), complete, Arrays.asList(7L)),
                "missing exact capability remains limited");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.LIMITED,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities,
                        new ReconcileReport(ReconcileReason.APP_RESUME, false,
                                Collections.singletonList(success), Collections.emptyList(), 100L),
                        Arrays.asList(7L)),
                "incomplete reconciliation remains limited");
        AlarmDeliveryTestSupport.assertEquals(
                ProtectionLevel.LIMITED,
                AlarmDeliveryPolicy.deriveProtection(fullCapabilities,
                        new ReconcileReport(ReconcileReason.APP_RESUME, true,
                                Collections.singletonList(success), Arrays.asList(8L), 100L),
                        Arrays.asList(7L, 8L)),
                "failed or missing alarm registration remains limited");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.isForceStopGuidanceRequired(30)
                        && AlarmDeliveryPolicy.isForceStopGuidanceRequired(34),
                "force-stop guidance remains reachable on every supported API");

        AlarmDeliveryTestSupport.assertEquals(
                0,
                AlarmDeliveryPolicy.countMissingCoreCapabilities(fullCapabilities, false),
                "all core capabilities ready produces zero missing core steps");
        AlarmDeliveryTestSupport.assertTrue(
                !AlarmDeliveryPolicy.shouldShowSetupWarning(fullCapabilities, false),
                "no setup warning when all core capabilities and ring channel are ready");
        AlarmDeliveryTestSupport.assertEquals(
                1,
                AlarmDeliveryPolicy.countRemainingSetupSteps(fullCapabilities, false, false),
                "battery keep-alive still counts as a remaining checklist step");
        AlarmDeliveryTestSupport.assertEquals(
                0,
                AlarmDeliveryPolicy.countRemainingSetupSteps(fullCapabilities, false, true),
                "all four capabilities ready produces zero remaining checklist steps");
        AlarmDeliveryTestSupport.assertTrue(
                AlarmDeliveryPolicy.shouldShowSetupWarning(
                        new CapabilitySnapshot(false, true, true, 100L), false),
                "missing exact alarm surfaces setup warning even with zero saved alarms");
        AlarmDeliveryTestSupport.assertEquals(
                2,
                AlarmDeliveryPolicy.countRemainingSetupSteps(
                        new CapabilitySnapshot(true, false, true, 100L), false, false),
                "missing notifications and battery keep-alive count as two setup steps");
        AlarmDeliveryTestSupport.assertEquals(
                1,
                AlarmDeliveryPolicy.countMissingCoreCapabilities(
                        new CapabilitySnapshot(true, true, true, 100L), true),
                "limited ring channel counts as a missing core capability");
        AlarmDeliveryTestSupport.assertEquals(
                4,
                AlarmDeliveryPolicy.countRemainingSetupSteps(
                        new CapabilitySnapshot(false, false, false, 100L), true, false),
                "all missing capabilities count as four setup steps without double-counting channel");
    }
}
