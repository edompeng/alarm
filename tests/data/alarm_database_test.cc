#include <cstdio>

#include "data/src/db/alarm_database_helper.h"
#include "data/src/repository/alarm_repository_impl.h"
#include "data/src/repository/holiday_repository_impl.h"
#include "tests/test_framework.h"

using namespace edom::alarm::data;

static const char* kTestDbPath = "test_smart_alarm.db";

bool TestAlarmEntityValidation() {
    AlarmEntity valid_alarm;
    valid_alarm.hour = 7;
    valid_alarm.minute = 30;
    valid_alarm.volume = 90;
    valid_alarm.crescendo_seconds = 20;
    valid_alarm.vibration_intensity = 80;
    valid_alarm.snooze_interval_minutes = 10;
    EXPECT_TRUE(valid_alarm.IsValid());

    AlarmEntity invalid_hour = valid_alarm;
    invalid_hour.hour = 25;
    EXPECT_FALSE(invalid_hour.IsValid());

    AlarmEntity invalid_minute = valid_alarm;
    invalid_minute.minute = 65;
    EXPECT_FALSE(invalid_minute.IsValid());

    AlarmEntity invalid_volume = valid_alarm;
    invalid_volume.volume = 120;
    EXPECT_FALSE(invalid_volume.IsValid());

    AlarmEntity invalid_crescendo = valid_alarm;
    invalid_crescendo.crescendo_seconds = 45;
    EXPECT_FALSE(invalid_crescendo.IsValid());

    AlarmEntity invalid_snooze = valid_alarm;
    invalid_snooze.snooze_interval_minutes = 0;
    EXPECT_FALSE(invalid_snooze.IsValid());

    return true;
}

bool TestDatabaseOpenAndTables() {
    std::remove(kTestDbPath);
    AlarmDatabaseHelper helper(kTestDbPath);
    EXPECT_TRUE(helper.Open());
    EXPECT_TRUE(helper.IsOpen());
    helper.Close();
    EXPECT_FALSE(helper.IsOpen());
    std::remove(kTestDbPath);
    return true;
}

bool TestAlarmCrudOperations() {
    std::remove(kTestDbPath);
    AlarmDatabaseHelper helper(kTestDbPath);
    EXPECT_TRUE(helper.Open());
    AlarmRepositoryImpl repo(&helper);

    AlarmEntity alarm;
    alarm.label = "Morning Workday Alarm";
    alarm.hour = 8;
    alarm.minute = 15;
    alarm.is_enabled = true;
    alarm.repeat_mode = RepeatMode::kStatutoryWorkdays;
    alarm.days_bitmask = 0x3E;
    alarm.volume = 85;
    alarm.crescendo_seconds = 15;
    alarm.vibration_pattern = "HEARTBEAT";
    alarm.vibration_intensity = 75;
    alarm.force_speaker = true;
    alarm.ringtone_type = "CUSTOM";
    alarm.ringtone_uri = "content://media/internal/audio/media/42";
    alarm.ringtone_fallback_uri = "content://settings/system/alarm_alert_fallback";
    alarm.snooze_interval_minutes = 12;
    alarm.snooze_max_count = 5;
    alarm.challenge_type = "MATH";
    alarm.challenge_difficulty = 2;
    alarm.tts_enabled = true;
    alarm.next_trigger_time = 1767226500000LL;
    alarm.created_at = 1767200000000LL;
    alarm.updated_at = 1767200001000LL;

    int64_t id = repo.InsertAlarm(alarm);
    EXPECT_TRUE(id > 0);

    AlarmEntity fetched;
    EXPECT_TRUE(repo.GetAlarmById(id, &fetched));
    EXPECT_EQ(fetched.id, id);
    EXPECT_EQ(fetched.label, std::string("Morning Workday Alarm"));
    EXPECT_EQ(fetched.hour, 8);
    EXPECT_EQ(fetched.minute, 15);
    EXPECT_TRUE(fetched.is_enabled);
    EXPECT_EQ(static_cast<int>(fetched.repeat_mode),
              static_cast<int>(RepeatMode::kStatutoryWorkdays));
    EXPECT_EQ(fetched.days_bitmask, 0x3E);
    EXPECT_EQ(fetched.volume, 85);
    EXPECT_EQ(fetched.crescendo_seconds, 15);
    EXPECT_EQ(fetched.vibration_pattern, std::string("HEARTBEAT"));
    EXPECT_EQ(fetched.vibration_intensity, 75);
    EXPECT_TRUE(fetched.force_speaker);
    EXPECT_EQ(fetched.ringtone_type, std::string("CUSTOM"));
    EXPECT_EQ(fetched.ringtone_uri, std::string("content://media/internal/audio/media/42"));
    EXPECT_EQ(fetched.ringtone_fallback_uri,
              std::string("content://settings/system/alarm_alert_fallback"));
    EXPECT_EQ(fetched.snooze_interval_minutes, 12);
    EXPECT_EQ(fetched.snooze_max_count, 5);
    EXPECT_EQ(fetched.challenge_type, std::string("MATH"));
    EXPECT_EQ(fetched.challenge_difficulty, 2);
    EXPECT_TRUE(fetched.tts_enabled);
    EXPECT_EQ(fetched.next_trigger_time, 1767226500000LL);
    EXPECT_EQ(fetched.created_at, 1767200000000LL);
    EXPECT_EQ(fetched.updated_at, 1767200001000LL);

    // Update alarm across all mutable columns
    fetched.label = "Updated Weekend Alarm";
    fetched.hour = 9;
    fetched.minute = 45;
    fetched.is_enabled = false;
    fetched.repeat_mode = RepeatMode::kSpecificDays;
    fetched.days_bitmask = 0x41;
    fetched.volume = 100;
    fetched.crescendo_seconds = 25;
    fetched.vibration_pattern = "STRONG";
    fetched.vibration_intensity = 95;
    fetched.force_speaker = false;
    fetched.ringtone_type = "LOCAL";
    fetched.ringtone_uri = "content://media/internal/audio/media/99";
    fetched.ringtone_fallback_uri = "content://settings/system/alarm_alert_default";
    fetched.snooze_interval_minutes = 5;
    fetched.snooze_max_count = -1;
    fetched.challenge_type = "SHAKE";
    fetched.challenge_difficulty = 3;
    fetched.tts_enabled = false;
    fetched.next_trigger_time = 1767318300000LL;
    fetched.updated_at = 1767200099000LL;
    EXPECT_TRUE(repo.UpdateAlarm(fetched));

    AlarmEntity updated;
    EXPECT_TRUE(repo.GetAlarmById(id, &updated));
    EXPECT_EQ(updated.id, id);
    EXPECT_EQ(updated.label, std::string("Updated Weekend Alarm"));
    EXPECT_EQ(updated.hour, 9);
    EXPECT_EQ(updated.minute, 45);
    EXPECT_FALSE(updated.is_enabled);
    EXPECT_EQ(static_cast<int>(updated.repeat_mode), static_cast<int>(RepeatMode::kSpecificDays));
    EXPECT_EQ(updated.days_bitmask, 0x41);
    EXPECT_EQ(updated.volume, 100);
    EXPECT_EQ(updated.crescendo_seconds, 25);
    EXPECT_EQ(updated.vibration_pattern, std::string("STRONG"));
    EXPECT_EQ(updated.vibration_intensity, 95);
    EXPECT_FALSE(updated.force_speaker);
    EXPECT_EQ(updated.ringtone_type, std::string("LOCAL"));
    EXPECT_EQ(updated.ringtone_uri, std::string("content://media/internal/audio/media/99"));
    EXPECT_EQ(updated.ringtone_fallback_uri,
              std::string("content://settings/system/alarm_alert_default"));
    EXPECT_EQ(updated.snooze_interval_minutes, 5);
    EXPECT_EQ(updated.snooze_max_count, -1);
    EXPECT_EQ(updated.challenge_type, std::string("SHAKE"));
    EXPECT_EQ(updated.challenge_difficulty, 3);
    EXPECT_FALSE(updated.tts_enabled);
    EXPECT_EQ(updated.next_trigger_time, 1767318300000LL);
    EXPECT_EQ(updated.created_at, 1767200000000LL);
    EXPECT_EQ(updated.updated_at, 1767200099000LL);

    // Insert additional alarms to verify GetAllAlarms and GetEnabledAlarms ordering/filtering
    AlarmEntity early_enabled;
    early_enabled.label = "Early Enabled";
    early_enabled.hour = 6;
    early_enabled.minute = 30;
    early_enabled.is_enabled = true;
    early_enabled.next_trigger_time = 2000;
    int64_t early_id = repo.InsertAlarm(early_enabled);
    EXPECT_TRUE(early_id > 0);

    AlarmEntity late_enabled;
    late_enabled.label = "Late Enabled";
    late_enabled.hour = 11;
    late_enabled.minute = 0;
    late_enabled.is_enabled = true;
    late_enabled.next_trigger_time = 1000;
    int64_t late_id = repo.InsertAlarm(late_enabled);
    EXPECT_TRUE(late_id > 0);

    // Pre-populate output vectors to ensure QueryAlarms clears stale elements
    std::vector<AlarmEntity> all_alarms(1);
    EXPECT_TRUE(repo.GetAllAlarms(&all_alarms));
    EXPECT_EQ(all_alarms.size(), 3);
    EXPECT_EQ(all_alarms[0].id, early_id);
    EXPECT_EQ(all_alarms[1].id, id);
    EXPECT_EQ(all_alarms[2].id, late_id);

    std::vector<AlarmEntity> enabled_alarms(2);
    EXPECT_TRUE(repo.GetEnabledAlarms(&enabled_alarms));
    EXPECT_EQ(enabled_alarms.size(), 2);
    EXPECT_EQ(enabled_alarms[0].id, late_id);
    EXPECT_EQ(enabled_alarms[0].next_trigger_time, 1000);
    EXPECT_EQ(enabled_alarms[1].id, early_id);
    EXPECT_EQ(enabled_alarms[1].next_trigger_time, 2000);

    // Skip rules
    EXPECT_TRUE(repo.AddSkipDate(id, "2026-10-01"));
    EXPECT_TRUE(repo.AddSkipDate(id, "2026-10-02"));

    std::vector<std::string> skip_dates;
    EXPECT_TRUE(repo.GetSkipDates(id, &skip_dates));
    EXPECT_EQ(skip_dates.size(), 2);
    EXPECT_EQ(skip_dates[0], std::string("2026-10-01"));
    EXPECT_EQ(skip_dates[1], std::string("2026-10-02"));

    EXPECT_TRUE(repo.ClearExpiredSkipDates("2026-10-02"));
    EXPECT_TRUE(repo.GetSkipDates(id, &skip_dates));
    EXPECT_EQ(skip_dates.size(), 1);
    EXPECT_EQ(skip_dates[0], std::string("2026-10-02"));

    // Delete
    EXPECT_TRUE(repo.DeleteAlarm(id));
    EXPECT_FALSE(repo.GetAlarmById(id, &fetched));

    helper.Close();
    std::remove(kTestDbPath);
    return true;
}

bool TestHolidayRepository() {
    std::remove(kTestDbPath);
    AlarmDatabaseHelper helper(kTestDbPath);
    EXPECT_TRUE(helper.Open());
    HolidayRepositoryImpl holiday_repo(&helper);

    EXPECT_FALSE(holiday_repo.HasYearData(2026));

    HolidayEntity rule1;
    rule1.date_str = "2026-01-01";
    rule1.year = 2026;
    rule1.day_type = DayType::kStatutoryHoliday;
    rule1.name = "元旦";
    rule1.updated_at = 1767225600000LL;

    HolidayEntity rule2;
    rule2.date_str = "2026-02-15";
    rule2.year = 2026;
    rule2.day_type = DayType::kCompensatoryWorkday;
    rule2.name = "春节补班";
    rule2.updated_at = 1767225601000LL;

    HolidayEntity rule_next_year;
    rule_next_year.date_str = "2027-01-01";
    rule_next_year.year = 2027;
    rule_next_year.day_type = DayType::kStatutoryHoliday;
    rule_next_year.name = "2027元旦";
    rule_next_year.updated_at = 1798761600000LL;

    std::vector<HolidayEntity> batch = {rule2, rule1, rule_next_year};
    EXPECT_TRUE(holiday_repo.BatchUpsertHolidayRules(batch));
    EXPECT_TRUE(holiday_repo.HasYearData(2026));

    HolidayEntity queried;
    EXPECT_TRUE(holiday_repo.GetRuleByDate("2026-01-01", &queried));
    EXPECT_EQ(queried.date_str, std::string("2026-01-01"));
    EXPECT_EQ(queried.year, 2026);
    EXPECT_EQ(static_cast<int>(queried.day_type), static_cast<int>(DayType::kStatutoryHoliday));
    EXPECT_EQ(queried.name, std::string("元旦"));
    EXPECT_EQ(queried.updated_at, 1767225600000LL);

    EXPECT_TRUE(holiday_repo.GetRuleByDate("2026-02-15", &queried));
    EXPECT_EQ(queried.date_str, std::string("2026-02-15"));
    EXPECT_EQ(queried.year, 2026);
    EXPECT_EQ(static_cast<int>(queried.day_type), static_cast<int>(DayType::kCompensatoryWorkday));
    EXPECT_EQ(queried.name, std::string("春节补班"));
    EXPECT_EQ(queried.updated_at, 1767225601000LL);

    std::vector<HolidayEntity> rules_2026(1);
    EXPECT_TRUE(holiday_repo.GetRulesForYear(2026, &rules_2026));
    EXPECT_EQ(rules_2026.size(), 2);
    EXPECT_EQ(rules_2026[0].date_str, std::string("2026-01-01"));
    EXPECT_EQ(rules_2026[0].year, 2026);
    EXPECT_EQ(static_cast<int>(rules_2026[0].day_type),
              static_cast<int>(DayType::kStatutoryHoliday));
    EXPECT_EQ(rules_2026[0].name, std::string("元旦"));
    EXPECT_EQ(rules_2026[0].updated_at, 1767225600000LL);

    EXPECT_EQ(rules_2026[1].date_str, std::string("2026-02-15"));
    EXPECT_EQ(rules_2026[1].year, 2026);
    EXPECT_EQ(static_cast<int>(rules_2026[1].day_type),
              static_cast<int>(DayType::kCompensatoryWorkday));
    EXPECT_EQ(rules_2026[1].name, std::string("春节补班"));
    EXPECT_EQ(rules_2026[1].updated_at, 1767225601000LL);

    helper.Close();
    std::remove(kTestDbPath);
    return true;
}

TEST_MAIN_BEGIN
RUN_TEST(TestAlarmEntityValidation);
RUN_TEST(TestDatabaseOpenAndTables);
RUN_TEST(TestAlarmCrudOperations);
RUN_TEST(TestHolidayRepository);
TEST_MAIN_END
