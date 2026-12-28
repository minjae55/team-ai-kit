#!/usr/bin/env python3
"""incident-analysis 감시 스크립트(watch.py)의 판별 로직 단위 테스트. DB·Prometheus 없이 돈다."""
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "..", "kit", "skills", "incident-analysis", "scripts"))
import watch  # noqa: E402


class FalseAlarmTest(unittest.TestCase):

    def test_schema_changes_are_not_slow_queries(self):
        self.assertTrue(watch.is_ddl("ALTER TABLE `inquiries` ADD CONSTRAINT `FKc5` FOREIGN KEY ( `last_sender_id` )"))
        self.assertTrue(watch.is_ddl("  create table orders (id bigint)"))
        self.assertTrue(watch.is_ddl("DROP TABLE IF EXISTS `users`"))
        self.assertFalse(watch.is_ddl("SELECT * FROM `orders` WHERE `status` = ?"))
        self.assertFalse(watch.is_ddl("UPDATE `orders` SET `created_at` = ?"), "컬럼 이름에 create가 있어도 DDL 아님")

    def test_other_dbs_are_split_from_the_app_db(self):
        rows = [{"db": "stylehub", "text": "SELECT * FROM `orders`", "count": 3},
                {"db": "", "text": "SELECT @@`version_comment` LIMIT ?", "count": 1},
                {"db": "stylehub_test", "text": "UPDATE `products` SET `stock` = ?", "count": 40},
                {"db": "mysql", "text": "SELECT 1", "count": 1}]
        mine, others = watch.split_by_db(rows, "stylehub")
        self.assertEqual(["stylehub", ""], [d["db"] for d in mine])
        self.assertEqual(["stylehub_test"], list(others), "시스템 스키마(mysql)는 뺌")
        self.assertEqual((rows, {}), watch.split_by_db(rows, ""), "대상 DB를 모르면 모두 대상")

    def test_lock_waits_go_to_the_test_db_only_when_the_app_was_idle(self):
        own = [{"text": "SELECT @@`version_comment` LIMIT ?", "count": 5},
               {"text": "SET SESSION TRANSACTION READ ONLY", "count": 5},
               {"text": "SELECT CONCAT_WS ( ? , `ID` ) FROM `information_schema` . `PROCESSLIST`", "count": 1}]
        self.assertFalse(watch.app_busy(own), "감시 스크립트 자신의 조회는 앱 일이 아님")
        self.assertTrue(watch.app_busy(own + [{"text": "SELECT * FROM `orders` WHERE `id` = ?", "count": 1}]))

    def test_label_and_switch(self):
        self.assertEqual("테스트 DB stylehub_test", watch.db_label("stylehub_test"))
        self.assertEqual("다른 DB billing", watch.db_label("billing"))
        os.environ["WATCH_TEST_DB"] = "off"
        try:
            self.assertFalse(watch.test_db_on())
        finally:
            del os.environ["WATCH_TEST_DB"]
        self.assertTrue(watch.test_db_on(), "기본은 표시")

    def test_postgres_watches_only_the_connected_db(self):
        self.assertIn("current_database()", watch.scoped_sqls("postgres")[0])


class DirectQueryTest(unittest.TestCase):

    def test_app_statements_counts_only_app_accounts(self):
        before = {("exporter", "localhost"): 10, ("stylehub", "172.18.0.1"): 100, ("", ""): 5}
        after = {("exporter", "localhost"): 30, ("stylehub", "172.18.0.1"): 140, ("", ""): 9}
        self.assertEqual(40, watch.app_statements(before, after, set(), "exporter"))

    def test_no_app_statements_when_only_watcher_account_ran(self):
        before = {("exporter", "localhost"): 10, ("stylehub", "172.18.0.1"): 100}
        after = {("exporter", "localhost"): 30, ("stylehub", "172.18.0.1"): 100}
        self.assertEqual(0, watch.app_statements(before, after, set(), "exporter"))

    def test_app_users_option_overrides_default(self):
        before = {("root", "localhost"): 0, ("stylehub", "%"): 0}
        after = {("root", "localhost"): 5, ("stylehub", "%"): 0}
        self.assertEqual(0, watch.app_statements(before, after, {"stylehub"}, "exporter"))

    def test_unknown_counts_are_treated_as_app(self):
        self.assertIsNone(watch.app_statements(None, {}, set(), "exporter"))
        self.assertFalse(watch.is_direct_only(None, []))

    def test_direct_only_needs_zero_app_statements_and_no_impact(self):
        self.assertTrue(watch.is_direct_only(0, []))
        self.assertFalse(watch.is_direct_only(0, ["행 락 대기 3건"]))
        self.assertFalse(watch.is_direct_only(12, []))


class TargetsTest(unittest.TestCase):

    def test_parse_targets(self):
        self.assertEqual([("GET", "/api/a", 300.0), ("POST", "/api/b", 800.0)],
                         watch.parse_targets("get:/api/a=300, POST:/api/b=800, 잘못된항목"))
        self.assertEqual([], watch.parse_targets(None))

    def test_target_checks_build_p95_and_error_rate(self):
        checks = watch.target_checks([("POST", "/api/b", 800.0)], 1.0)
        self.assertEqual(2, len(checks))
        self.assertIn('uri="/api/b",method="POST"', checks[0][1])
        self.assertAlmostEqual(0.8, checks[0][2])
        self.assertIn('status=~"5.."', checks[1][1])
        self.assertEqual(1.0, checks[1][2])

    def test_no_error_rate_check_without_threshold(self):
        self.assertEqual(1, len(watch.target_checks([("GET", "/api/a", 300.0)], None)))


if __name__ == "__main__":
    unittest.main()
