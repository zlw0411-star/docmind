package com.example.docmind.service;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.ai.transformer.splitter.TokenTextSplitter;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;

/**
 * 文档入库：解析 -> 切分 -> 向量化 -> 存向量库 + 文档仓库（供 BM25）-> 持久化。
 */
@Service
public class IngestService {

    private static final Logger log = LoggerFactory.getLogger(IngestService.class);

    private final VectorStore vectorStore;
    private final DocumentStore documentStore;
    private final VectorStorePersistence vectorStorePersistence;
    private final TokenTextSplitter splitter = new TokenTextSplitter();

    public IngestService(VectorStore vectorStore,
                         DocumentStore documentStore,
                         VectorStorePersistence vectorStorePersistence) {
        this.vectorStore = vectorStore;
        this.documentStore = documentStore;
        this.vectorStorePersistence = vectorStorePersistence;
    }

    public record IngestResult(String fullText, int chunks) {}

    public int ingest(Resource resource) {
        return ingestWithText(resource).chunks();
    }

    public IngestResult ingestWithText(Resource resource) {
        TikaDocumentReader reader = new TikaDocumentReader(resource);
        List<Document> documents = reader.get();
        StringBuilder fullText = new StringBuilder();
        for (Document doc : documents) {
            if (doc.getText() != null && !doc.getText().isBlank()) {
                if (!fullText.isEmpty()) {
                    fullText.append("\n\n");
                }
                fullText.append(doc.getText().trim());
            }
        }
        String filename = resource.getFilename();
        List<Document> chunks = splitter.apply(documents);
        if (filename != null && !filename.isBlank()) {
            for (Document chunk : chunks) {
                chunk.getMetadata().putIfAbsent("source", filename);
            }
        }
        if (!chunks.isEmpty()) {
            try {
                vectorStore.add(chunks);
                vectorStorePersistence.save();
            } catch (Exception e) {
                log.warn("向量化入库失败（已降级为仅 BM25 索引，请检查 API Key）: {}", e.toString());
            }
            documentStore.addAll(chunks);
        }
        return new IngestResult(fullText.toString(), chunks.size());
    }
}
