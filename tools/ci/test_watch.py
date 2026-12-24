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

    def test_mysql_watches_only_the_app_schema(self):
        stats = watch.scoped_sqls("mysql", "stylehub")[0]
        self.assertIn("SCHEMA_NAME = 'stylehub'", stats, "테스트 스키마(stylehub_test)는 뺌")
        self.assertNotIn("SCHEMA_NAME", watch.scoped_sqls("mysql", "")[0], "DB 이름이 없으면 모두 봄")
        self.assertIn("SCHEMA_NAME = 'shopx'", watch.scoped_sqls("mysql", "shop';x")[0], "이름에 따옴표를 넣어도 조회문이 깨지지 않음")

    def test_postgres_watches_only_the_connected_db(self):
        self.assertIn("current_database()", watch.scoped_sqls("postgres", "")[0])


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
