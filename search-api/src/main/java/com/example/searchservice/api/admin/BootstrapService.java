package com.example.searchservice.api.admin;

import com.example.searchservice.api.outbox.EventSource;
import com.example.searchservice.api.outbox.OutboxWriter;
import com.example.searchservice.api.repository.DocumentRepository;
import com.example.searchservice.api.web.dto.ReindexRequest;
import com.example.searchservice.common.entity.Document;
import com.example.searchservice.common.entity.DocumentStatus;
import com.example.searchservice.common.event.ActionType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Emergency/recovery reindex path: replays "everything for tenant X updated
 * in [from, to)" through the exact same outbox -> Kafka -> indexer-worker
 * pipeline normal writes use, rather than a bespoke one-off script. This is
 * the answer to "the ES index got dropped / a mapping changed / a bug
 * corrupted some documents' index state" — there was previously no recovery
 * path except manual SQL.
 *
 * Deliberately reads from the primary, not the replica: this is a low-
 * volume, operator-triggered admin action, not the hot path indexer-worker
 * runs per event, so there's no reason to accept replica lag here.
 */
@Service
@Slf4j
public class BootstrapService {

    private static final int PAGE_SIZE = 200;

    private final DocumentRepository documentRepository;
    private final OutboxWriter outboxWriter;

    public BootstrapService(DocumentRepository documentRepository, OutboxWriter outboxWriter) {
        this.documentRepository = documentRepository;
        this.outboxWriter = outboxWriter;
    }

    public int reindex(ReindexRequest request) {
        Instant from = request.fromUpdatedAt() != null ? request.fromUpdatedAt() : Instant.EPOCH;
        Instant to = request.toUpdatedAt() != null ? request.toUpdatedAt() : Instant.now();

        int page = 0;
        int queued = 0;
        Page<Document> batch;
        do {
            batch = documentRepository.findByTenantIdAndUpdatedAtBetween(
                    request.tenantId(), from, to, PageRequest.of(page, PAGE_SIZE));
            queued += writeOutboxBatch(batch);
            page++;
        } while (batch.hasNext());

        log.info("Bootstrap reindex queued {} documents for tenant {} (window {} to {})",
                queued, request.tenantId(), from, to);
        return queued;
    }

    @Transactional
    int writeOutboxBatch(Page<Document> batch) {
        int queued = 0;
        for (Document document : batch) {
            if (document.getStatus() == DocumentStatus.DELETED) {
                // Nothing to reindex; indexer-worker also guards against
                // this independently (defense in depth) in case a caller
                // other than this service ever queues one.
                continue;
            }
            // CONTENT_UPDATED, not CREATE: this forces a full reindex
            // (including embedding recompute), which is what you want when
            // recovering from a dropped/corrupted index — a METADATA_UPDATED
            // partial update would assume the ES doc already exists and
            // just merge fields into it, which is exactly wrong here.
            // Tagged BOOTSTRAP, not the 3-arg overload's implicit LIVE: OutboxRelay
            // routes this to document-events-bootstrap, a separate topic from the
            // one live traffic uses, so a reindex covering an entire tenant/time
            // window can't sit in front of, or slow down, real-time writes.
            outboxWriter.write(document.getId(), document.getTenantId(), ActionType.CONTENT_UPDATED,
                    EventSource.BOOTSTRAP);
            queued++;
        }
        return queued;
    }
}
