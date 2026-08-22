-- Distinguishes live writes from bootstrap/backfill replays so OutboxRelay
-- can route each row to the correct Kafka topic (see OutboxRelay,
-- KafkaTopicConfig). Existing rows are LIVE by definition.
ALTER TABLE document_outbox ADD COLUMN source VARCHAR(16) NOT NULL DEFAULT 'LIVE';
