package com.edom.alarm.core.scheduler;

import com.edom.alarm.core.scheduler.AlarmDeliveryModels.MissedState;
import com.edom.alarm.core.scheduler.AlarmDeliveryModels.StoredAlarm;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/** Failure-first tests for the sole calendar and timezone occurrence authority. */
public final class NextOccurrenceCalculatorTest {
  private static final ZoneId UTC = ZoneId.of("UTC");

  private NextOccurrenceCalculatorTest() {}

  public static void main(String[] args) {
    System.exit(
        AlarmDeliveryTestSupport.runSuite(
            "NextOccurrenceCalculatorTest", NextOccurrenceCalculatorTest::runAll));
  }

  private static void runAll() {
    resolvesCustomDayBitmaskUsingSundayAsBitZero();
    returnsZeroForEmptyWeekdayBitmask();
    checksPresetWeekBoundaries();
    appliesStatutoryHolidaysAndMakeupWorkdays();
    skipsExplicitlySkippedDates();
    ignoresMalformedAndNullSkippedDates();
    doesNotRollOverASkippedOneShotAlarm();
    resolvesOneShotToTomorrowWhenTodayHasPassed();
    doesNotResurrectAnExpiredQuickNap();
    recalculatesUsingTheSuppliedZone();
    resolvesDstGapsAndOverlapsDeterministically();
    queriesScheduledDatesForRecurringDisabledAndSkippedAlarms();
    queriesScheduledDatesAcrossZonesAndDstBoundaries();
    queriesScheduledDatesAndFutureOccurrenceForOneShotAndQuickNap();
    checksFutureOccurrenceAcrossDisabledAlarmsAnd370DayHorizon();
    supportsDefaultQueryMethodsOnLambdaCalculators();
  }

  private static void resolvesCustomDayBitmaskUsingSundayAsBitZero() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    StoredAlarm mondayOnly = alarm(1, 1 << 1, false, Collections.emptySet(), 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(
            mondayOnly, Instant.parse("2026-06-07T10:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-08T09:00:00Z").toEpochMilli(),
        trigger,
        "bit one selects Monday when bit zero is Sunday");
  }

  private static void returnsZeroForEmptyWeekdayBitmask() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    StoredAlarm emptyMask = alarm(1, 0, false, Collections.emptySet(), 9, 0);
    StoredAlarm outOfRangeMask = alarm(1, 0x80, false, Collections.emptySet(), 9, 0);
    Instant now = Instant.parse("2026-06-07T10:00:00Z");

    AlarmDeliveryTestSupport.assertEquals(
        0L,
        calculator.calculateNextTriggerAtMs(emptyMask, now, UTC),
        "empty custom weekday mask returns 0 without scanning");
    AlarmDeliveryTestSupport.assertEquals(
        0L,
        calculator.calculateNextTriggerAtMs(outOfRangeMask, now, UTC),
        "custom weekday mask with no bits in 0x7f returns 0");
  }

  private static void checksPresetWeekBoundaries() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Instant saturday = Instant.parse("2026-12-26T11:58:00Z");
    StoredAlarm workweek = alarm(1, 0x3e, false, Collections.emptySet(), 12, 0);
    StoredAlarm weekends = alarm(1, 0x41, false, Collections.emptySet(), 12, 0);
    StoredAlarm daily = alarm(1, 0x7f, false, Collections.emptySet(), 12, 0);
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-12-28T12:00:00Z").toEpochMilli(),
        calculator.calculateNextTriggerAtMs(workweek, saturday, UTC),
        "Mon-Fri ignores the weekend, independently of the statutory calendar");
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-12-26T12:00:00Z").toEpochMilli(),
        calculator.calculateNextTriggerAtMs(weekends, saturday, UTC),
        "Saturday matches a weekend preset");
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-12-27T12:00:00Z").toEpochMilli(),
        calculator.calculateNextTriggerAtMs(weekends, saturday.plusSeconds(120), UTC),
        "Sunday follows an elapsed Saturday alarm");
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-12-27T12:00:00Z").toEpochMilli(),
        calculator.calculateNextTriggerAtMs(daily, saturday.plusSeconds(120), UTC),
        "daily includes Sunday");
  }

  private static void appliesStatutoryHolidaysAndMakeupWorkdays() {
    StoredAlarm statutory = alarm(2, 0, false, Collections.emptySet(), 8, 0);

    FakeHolidayCalendar holidayCalendar = new FakeHolidayCalendar();
    holidayCalendar.addWorkday(LocalDate.of(2026, 6, 10));
    NextOccurrenceCalculator holidayCalculator = new DefaultNextOccurrenceCalculator(holidayCalendar);

    long afterHoliday =
        holidayCalculator.calculateNextTriggerAtMs(
            statutory, Instant.parse("2026-06-07T12:00:00Z"), UTC);
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-10T08:00:00Z").toEpochMilli(),
        afterHoliday,
        "statutory holidays and rest days are skipped until the next workday");

    FakeHolidayCalendar makeupCalendar = new FakeHolidayCalendar();
    makeupCalendar.addWorkday(LocalDate.of(2026, 6, 13));
    NextOccurrenceCalculator makeupCalculator = new DefaultNextOccurrenceCalculator(makeupCalendar);

    long makeupSaturday =
        makeupCalculator.calculateNextTriggerAtMs(
            statutory, Instant.parse("2026-06-12T12:00:00Z"), UTC);
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-13T08:00:00Z").toEpochMilli(),
        makeupSaturday,
        "calendar-provided make-up Saturday is a statutory workday");
  }

  private static void skipsExplicitlySkippedDates() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Set<String> skippedDates = new HashSet<>();
    skippedDates.add("2026-06-08");
    StoredAlarm daily = alarm(1, 0x7f, false, skippedDates, 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(daily, Instant.parse("2026-06-07T12:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-09T09:00:00Z").toEpochMilli(),
        trigger,
        "skip date excludes an otherwise matching occurrence");
  }

  private static void ignoresMalformedAndNullSkippedDates() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Set<String> skippedDates = new HashSet<>();
    skippedDates.add("not-a-date");
    skippedDates.add("2026-02-30");
    skippedDates.add("");
    skippedDates.add(null);
    skippedDates.add("2026-06-08");
    StoredAlarm daily = alarm(1, 0x7f, false, skippedDates, 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(daily, Instant.parse("2026-06-07T12:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-09T09:00:00Z").toEpochMilli(),
        trigger,
        "malformed and null skip entries are ignored while valid skip dates still apply");
  }

  private static void doesNotResurrectAnExpiredQuickNap() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    StoredAlarm quickNap = alarm(0, 0, true, Collections.emptySet(), 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(quickNap, Instant.parse("2026-06-08T10:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(0L, trigger, "expired Quick Nap has no replacement occurrence");
  }

  private static void doesNotRollOverASkippedOneShotAlarm() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Set<String> skippedDates = new HashSet<>();
    skippedDates.add("2026-06-08");
    StoredAlarm oneShot = alarm(0, 0, false, skippedDates, 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(oneShot, Instant.parse("2026-06-07T12:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(
        0L, trigger, "a skipped one-shot occurrence is not replaced by another date");
    AlarmDeliveryTestSupport.assertEquals(
        0L, calculator.calculateNextTriggerAtMs(oneShot, Instant.parse("2026-06-08T07:00:00Z"), UTC),
        "skipping today's future one-shot must not silently schedule tomorrow");
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-09T09:00:00Z").toEpochMilli(),
        calculator.calculateNextTriggerAtMs(oneShot, Instant.parse("2026-06-08T09:00:00Z"), UTC),
        "a past skip does not block the next one-shot");
  }

  private static void resolvesOneShotToTomorrowWhenTodayHasPassed() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    StoredAlarm oneShot = alarm(0, 0, false, Collections.emptySet(), 9, 0);

    long trigger =
        calculator.calculateNextTriggerAtMs(oneShot, Instant.parse("2026-06-07T12:00:00Z"), UTC);

    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-08T09:00:00Z").toEpochMilli(),
        trigger,
        "a one-shot alarm rolls to tomorrow when today's time has passed");
  }

  private static void recalculatesUsingTheSuppliedZone() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    StoredAlarm daily = alarm(1, 0x7f, false, Collections.emptySet(), 9, 0);
    Instant now = Instant.parse("2026-06-01T00:30:00Z");

    long shanghai = calculator.calculateNextTriggerAtMs(daily, now, ZoneId.of("Asia/Shanghai"));
    long newYork = calculator.calculateNextTriggerAtMs(daily, now, ZoneId.of("America/New_York"));

    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-01T01:00:00Z").toEpochMilli(), shanghai, "Shanghai local time is used");
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-06-01T13:00:00Z").toEpochMilli(), newYork, "New York local time is used");
  }

  private static void resolvesDstGapsAndOverlapsDeterministically() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    ZoneId newYork = ZoneId.of("America/New_York");

    long gap =
        calculator.calculateNextTriggerAtMs(
            alarm(1, 0x7f, false, Collections.emptySet(), 2, 30),
            Instant.parse("2026-03-08T05:00:00Z"),
            newYork);
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-03-08T07:30:00Z").toEpochMilli(),
        gap,
        "DST gap shifts the local 02:30 occurrence forward");

    long overlap =
        calculator.calculateNextTriggerAtMs(
            alarm(1, 0x7f, false, Collections.emptySet(), 1, 30),
            Instant.parse("2026-11-01T04:00:00Z"),
            newYork);
    AlarmDeliveryTestSupport.assertEquals(
        Instant.parse("2026-11-01T05:30:00Z").toEpochMilli(),
        overlap,
        "DST overlap chooses the earlier offset deterministically");
  }

  private static void queriesScheduledDatesForRecurringDisabledAndSkippedAlarms() {
    FakeHolidayCalendar holidayCalendar = new FakeHolidayCalendar();
    holidayCalendar.addWorkday(LocalDate.of(2026, 6, 8));
    holidayCalendar.addWorkday(LocalDate.of(2026, 6, 13));
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(holidayCalendar);

    Set<String> skipped = Set.of("2026-06-08", "2026-06-15");
    StoredAlarm disabledMonday = alarm(1, 1 << 1, false, skipped, 9, 0).withEnabled(false);
    Instant beforeCutoff = Instant.parse("2026-06-08T08:59:59Z");
    Instant atCutoff = Instant.parse("2026-06-08T09:00:00Z");

    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(disabledMonday, LocalDate.of(2026, 6, 1), beforeCutoff, UTC),
        "past matching dates are not scheduled");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(disabledMonday, LocalDate.of(2026, 6, 8), beforeCutoff, UTC),
        "disabled and skipped alarm still reports today before cutoff");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(disabledMonday, LocalDate.of(2026, 6, 8), atCutoff, UTC),
        "today is not scheduled once alarm time is reached");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(disabledMonday, LocalDate.of(2026, 6, 9), beforeCutoff, UTC),
        "non-matching weekday returns false");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(disabledMonday, LocalDate.of(2026, 6, 15), beforeCutoff, UTC),
        "future skipped matching weekday still reports true");

    StoredAlarm statutory = alarm(2, 0, false, Set.of("2026-06-13"), 8, 0).withEnabled(false);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(statutory, LocalDate.of(2026, 6, 13), beforeCutoff, UTC),
        "statutory make-up workday is scheduled even when disabled and skipped");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(statutory, LocalDate.of(2026, 6, 10), beforeCutoff, UTC),
        "statutory non-workday is not scheduled");
  }

  private static void queriesScheduledDatesAcrossZonesAndDstBoundaries() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    ZoneId newYork = ZoneId.of("America/New_York");

    StoredAlarm gapAlarm = alarm(1, 0x7f, false, Collections.emptySet(), 2, 30);
    LocalDate springForward = LocalDate.of(2026, 3, 8);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(
            gapAlarm, springForward, Instant.parse("2026-03-08T07:29:59Z"), newYork),
        "DST gap alarm at 02:30 (shifted to 03:30 EDT) is still scheduled before 07:30Z");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(
            gapAlarm, springForward, Instant.parse("2026-03-08T07:30:00Z"), newYork),
        "DST gap alarm is no longer scheduled at 07:30Z");

    StoredAlarm overlapAlarm = alarm(1, 0x7f, false, Collections.emptySet(), 1, 30);
    LocalDate fallBack = LocalDate.of(2026, 11, 1);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(
            overlapAlarm, fallBack, Instant.parse("2026-11-01T05:29:59Z"), newYork),
        "DST overlap alarm uses earlier offset and is scheduled before 05:30Z");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(
            overlapAlarm, fallBack, Instant.parse("2026-11-01T05:30:00Z"), newYork),
        "DST overlap alarm is no longer scheduled at 05:30Z");
  }

  private static void queriesScheduledDatesAndFutureOccurrenceForOneShotAndQuickNap() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Instant now = Instant.parse("2026-06-08T09:00:15Z");

    // Disabled one-shot whose time has passed rolls to tomorrow.
    StoredAlarm disabledOneShot = alarm(0, 0, false, Collections.emptySet(), 9, 0).withEnabled(false);
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(disabledOneShot, LocalDate.of(2026, 6, 8), now, UTC),
        "disabled one-shot past today's time is not scheduled today");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(disabledOneShot, LocalDate.of(2026, 6, 9), now, UTC),
        "disabled one-shot rolls over to tomorrow");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.hasFutureOccurrence(disabledOneShot, now, UTC),
        "disabled one-shot without skip still has a future occurrence");
    AlarmDeliveryTestSupport.assertEquals(
        0L, calculator.calculateNextTriggerAtMs(disabledOneShot, now, UTC),
        "calculateNextTriggerAtMs remains 0 for disabled alarms");

    StoredAlarm skippedDisabledOneShot =
        alarm(0, 0, false, Set.of("2026-06-09"), 9, 0).withEnabled(false);
    AlarmDeliveryTestSupport.assertFalse(
        calculator.hasFutureOccurrence(skippedDisabledOneShot, now, UTC),
        "skipping the single one-shot date exhausts future occurrences");

    // Enabled one-shot pending seconds into the displayed minute uses nextTriggerAtMs.
    long pendingTrigger = Instant.parse("2026-06-08T09:00:30Z").toEpochMilli();
    StoredAlarm pendingOneShot =
        alarm(0, 0, false, Collections.emptySet(), 9, 0).withOccurrence(pendingTrigger, 1L);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(pendingOneShot, LocalDate.of(2026, 6, 8), now, UTC),
        "enabled one-shot with future nextTriggerAtMs is scheduled on its trigger date");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(pendingOneShot, LocalDate.of(2026, 6, 9), now, UTC),
        "enabled one-shot with future nextTriggerAtMs does not also schedule tomorrow");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.hasFutureOccurrence(pendingOneShot, now, UTC),
        "unskipped pending one-shot has a future occurrence");

    StoredAlarm skippedPendingOneShot = new StoredAlarm(
        7L, 9, 0, true, 0, 0, "Once", false, "", "", true,
        Set.of("2026-06-08"), pendingTrigger, 1L, "7:1:" + pendingTrigger, "", MissedState.NONE, "{}");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.hasFutureOccurrence(skippedPendingOneShot, now, UTC),
        "skipping an enabled one-shot's trigger date exhausts future occurrences");

    // Quick Nap: respects nextTriggerAtMs and zoneId, and checks skippedDates in hasFutureOccurrence.
    long napTrigger = Instant.parse("2026-06-08T23:30:00Z").toEpochMilli();
    ZoneId shanghai = ZoneId.of("Asia/Shanghai"); // 2026-06-09 07:30+08:00
    StoredAlarm activeNap =
        alarm(0, 0, true, Collections.emptySet(), 9, 0).withOccurrence(napTrigger, 1L);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(activeNap, LocalDate.of(2026, 6, 9), now, shanghai),
        "Quick Nap resolves trigger date in the supplied zone");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(activeNap, LocalDate.of(2026, 6, 8), now, shanghai),
        "Quick Nap does not match UTC date when zone shifts it to next day");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.hasFutureOccurrence(activeNap, now, shanghai),
        "unskipped future Quick Nap has a future occurrence");

    StoredAlarm skippedNap = new StoredAlarm(
        7L, 9, 0, true, 0, 0, "Nap", true, "", "", true,
        Set.of("2026-06-09"), napTrigger, 1L, "7:1:" + napTrigger, "", MissedState.NONE, "{}");
    AlarmDeliveryTestSupport.assertTrue(
        calculator.isScheduledOnDate(skippedNap, LocalDate.of(2026, 6, 9), now, shanghai),
        "isScheduledOnDate ignores skippedDates for Quick Nap");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.hasFutureOccurrence(skippedNap, now, shanghai),
        "skipping the single Quick Nap date returns false from hasFutureOccurrence");
    AlarmDeliveryTestSupport.assertEquals(
        napTrigger, calculator.calculateNextTriggerAtMs(skippedNap, now, shanghai),
        "calculateNextTriggerAtMs preserves Quick Nap return semantics");

    StoredAlarm expiredNap =
        alarm(0, 0, true, Collections.emptySet(), 9, 0)
            .withOccurrence(Instant.parse("2026-06-08T09:00:00Z").toEpochMilli(), 1L);
    AlarmDeliveryTestSupport.assertFalse(
        calculator.isScheduledOnDate(expiredNap, LocalDate.of(2026, 6, 8), now, UTC),
        "expired Quick Nap is not scheduled");
    AlarmDeliveryTestSupport.assertFalse(
        calculator.hasFutureOccurrence(expiredNap, now, UTC),
        "expired Quick Nap has no future occurrence");
  }

  private static void checksFutureOccurrenceAcrossDisabledAlarmsAnd370DayHorizon() {
    NextOccurrenceCalculator calculator = new DefaultNextOccurrenceCalculator(new FakeHolidayCalendar());
    Instant now = Instant.parse("2026-06-08T08:00:00Z");
    LocalDate start = LocalDate.of(2026, 6, 8);

    StoredAlarm disabledDaily = alarm(1, 0x7f, false, Collections.emptySet(), 9, 0).withEnabled(false);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.hasFutureOccurrence(disabledDaily, now, UTC),
        "disabled recurring alarm with unskipped future dates returns true");

    Set<String> all370Skipped = new HashSet<>();
    for (int offset = 0; offset <= 370; offset++) {
      all370Skipped.add(start.plusDays(offset).toString());
    }
    StoredAlarm exhaustedDaily = alarm(1, 0x7f, false, all370Skipped, 9, 0);
    AlarmDeliveryTestSupport.assertFalse(
        calculator.hasFutureOccurrence(exhaustedDaily, now, UTC),
        "skipping all dates through MAX_SEARCH_DAYS (370) returns false");

    Set<String> almostExhausted = new HashSet<>(all370Skipped);
    almostExhausted.remove(start.plusDays(370).toString());
    StoredAlarm day370Daily = alarm(1, 0x7f, false, almostExhausted, 9, 0);
    AlarmDeliveryTestSupport.assertTrue(
        calculator.hasFutureOccurrence(day370Daily, now, UTC),
        "unskipped date at day 370 boundary still returns true");
  }

  private static void supportsDefaultQueryMethodsOnLambdaCalculators() {
    long trigger = Instant.parse("2026-06-10T09:00:00Z").toEpochMilli();
    NextOccurrenceCalculator lambda = (alarm, now, zone) -> trigger;
    StoredAlarm daily = alarm(1, 0x7f, false, Collections.emptySet(), 9, 0).withEnabled(false);
    Instant now = Instant.parse("2026-06-08T08:00:00Z");

    AlarmDeliveryTestSupport.assertTrue(
        lambda.isScheduledOnDate(daily, LocalDate.of(2026, 6, 10), now, UTC),
        "default isScheduledOnDate works on single-method lambda implementations");
    AlarmDeliveryTestSupport.assertFalse(
        lambda.isScheduledOnDate(daily, LocalDate.of(2026, 6, 11), now, UTC),
        "default isScheduledOnDate returns false for non-matching date");
    AlarmDeliveryTestSupport.assertTrue(
        lambda.hasFutureOccurrence(daily, now, UTC),
        "default hasFutureOccurrence works on single-method lambda implementations");
  }

  private static StoredAlarm alarm(
      int repeatMode,
      int daysBitmask,
      boolean quickNap,
      Set<String> skippedDates,
      int hour,
      int minute) {
    return new StoredAlarm(
        7L,
        hour,
        minute,
        true,
        repeatMode,
        daysBitmask,
        "Calendar",
        quickNap,
        "",
        "",
        true,
        skippedDates,
        0L,
        0L,
        "",
        "",
        MissedState.NONE,
        "{}");
  }

  private static final class FakeHolidayCalendar implements NextOccurrenceCalculator.HolidayCalendar {
    private final Set<LocalDate> workdays = new HashSet<>();

    void addWorkday(LocalDate date) {
      workdays.add(date);
    }

    @Override
    public boolean isStatutoryWorkday(LocalDate date) {
      return workdays.contains(date);
    }
  }
}
