package com.example.searchservice.common.embedding;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Random;

/**
 * STAND-IN for a real embedding model, shared by indexer-worker (index
 * time) and search-api (query time) so both sides of the vector pipeline
 * agree. Produces a deterministic pseudo-embedding by hashing text into a
 * seed and sampling a unit vector from it — this demonstrates the Qdrant
 * indexing/query wiring end-to-end, but it is NOT semantically meaningful:
 * unlike a real model, similar meaning does not imply a nearby vector here.
 * In production this would call a real embedding model (hosted API or a
 * local sentence-transformers model) — see docs/ARCHITECTURE.md.
 */
@Service
public class MockEmbeddingService {

    private final int vectorSize;

    public MockEmbeddingService(@Value("${app.embedding.vector-size:32}") int vectorSize) {
        this.vectorSize = vectorSize;
    }

    public float[] embed(String title, String content) {
        long seed = seedFor(title + " " + content);
        Random random = new Random(seed);
        float[] vector = new float[vectorSize];
        double sumSquares = 0;
        for (int i = 0; i < vectorSize; i++) {
            double v = random.nextGaussian();
            vector[i] = (float) v;
            sumSquares += v * v;
        }
        double norm = Math.sqrt(sumSquares);
        if (norm > 0) {
            for (int i = 0; i < vectorSize; i++) {
                vector[i] = (float) (vector[i] / norm);
            }
        }
        return vector;
    }

    private long seedFor(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            long seed = 0;
            for (int i = 0; i < 8; i++) {
                seed = (seed << 8) | (hash[i] & 0xff);
            }
            return seed;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
