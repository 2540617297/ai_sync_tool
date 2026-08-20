-- 测试专用：第一条 DDL 必须随第二条语法错误整体回滚，禁止残留半升级结构。
CREATE TABLE migration_transaction_probe(id TEXT PRIMARY KEY);
THIS IS NOT VALID SQLITE;
