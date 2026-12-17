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
        return ingestWithText(resource, "default").chunks();
    }

    public int ingest(Resource resource, String ownerId) {
        return ingestWithText(resource, ownerId).chunks();
    }

    public IngestResult ingestWithText(Resource resource) {
        return ingestWithText(resource, "default");
    }

    public IngestResult ingestWithText(Resource resource, String ownerId) {
        String resolvedOwner = (ownerId == null || ownerId.isBlank()) ? "default" : ownerId;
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
        for (Document chunk : chunks) {
            if (filename != null && !filename.isBlank()) {
                chunk.getMetadata().putIfAbsent("source", filename);
            }
            chunk.getMetadata().put("owner", resolvedOwner);
        }
        if (!chunks.isEmpty()) {
            // 同名文件覆盖入库时先清理旧切片，避免 BM25 与向量库重复堆积
            if (filename != null && !filename.isBlank()) {
                deleteBySource(resolvedOwner, filename);
            }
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

    /**
     * 同步删除指定会话与来源文件在 BM25 与向量库中的全部切片，避免删除简历后残留幽灵数据。
     */
    public void deleteBySource(String ownerId, String source) {
        if (source == null || source.isBlank()) {
            return;
        }
        List<String> removedIds = documentStore.removeBySource(ownerId, source);
        if (!removedIds.isEmpty()) {
            try {
                vectorStore.delete(removedIds);
                vectorStorePersistence.save();
            } catch (Exception e) {
                log.warn("向量库删除旧切片失败（source={}）: {}", source, e.toString());
            }
        }
    }
}
