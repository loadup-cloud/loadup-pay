-- Approximate statistics for one application's current schema. No table data or payloads.
SELECT s.relname, s.n_live_tup, s.n_dead_tup, pg_total_relation_size(s.relid) AS bytes,
       s.last_analyze, s.last_autoanalyze, s.seq_scan, s.idx_scan
FROM pg_stat_user_tables s WHERE s.schemaname = current_schema()
ORDER BY bytes DESC, s.relname;

SELECT i.relname, i.indexrelname, i.idx_scan, pg_relation_size(i.indexrelid) AS bytes,
       d.stats_reset, x.indisprimary, x.indisunique
FROM pg_stat_user_indexes i JOIN pg_index x ON i.indexrelid = x.indexrelid
JOIN pg_stat_database d ON d.datname = current_database()
WHERE i.schemaname = current_schema() ORDER BY bytes DESC, i.indexrelname;
