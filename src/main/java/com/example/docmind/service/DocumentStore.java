package com.example.docmind.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;

/**
 * 文档仓库：保存所有切片（供 BM25 关键词检索），并做本地 JSON 持久化，
 * 这样重启后 BM25 索引不丢（向量库另有持久化）。
 */
@Service
public class DocumentStore {

    private static final Logger log = LoggerFactory.getLogger(DocumentStore.class);
    private static final Path DEFAULT_FILE = Path.of("data", "docs.json");

    private record IndexSnapshot(List<Document> docs, Bm25Index bm25) {}

    private final Path file;
    private final List<Document> documents = new ArrayList<>();
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile IndexSnapshot snapshot = new IndexSnapshot(List.of(), new Bm25Index());

    @Autowired
    public DocumentStore() {
        this(DEFAULT_FILE);
    }

    DocumentStore(Path file) {
        this.file = file;
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(file)) {
                List<Map<String, Object>> list = mapper.readValue(file.toFile(), new TypeReference<>() {});
                documents.clear();
                for (Map<String, Object> m : list) {
                    String id = (String) m.get("id");
                    String text = (String) m.get("text");
                    @SuppressWarnings("unchecked")
                    Map<String, Object> meta = (Map<String, Object>) m.getOrDefault("metadata", new LinkedHashMap<>());
                    if (id != null && !id.isBlank()) {
                        documents.add(new Document(id, text, meta));
                    } else {
                        documents.add(new Document(text, meta));
                    }
                }
                rebuild();
                log.info("DocumentStore 载入 {} 个切片", documents.size());
            }
        } catch (Exception e) {
            log.warn("DocumentStore 载入失败: {}", e.toString());
        }
    }

    public synchronized void addAll(List<Document> docs) {
        documents.addAll(docs);
        rebuild();
        persist();
    }

    /**
     * 按 owner 与 source 移除对应切片并返回已移除的文档 ID 列表，供向量库同步删除。
     */
    public synchronized List<String> removeBySource(String ownerId, String source) {
        if (source == null || source.isBlank()) {
            return List.of();
        }
        String targetOwner = (ownerId == null || ownerId.isBlank()) ? "default" : ownerId;
        List<String> removedIds = new ArrayList<>();
        boolean removedAny = documents.removeIf(doc -> {
            Object docSource = doc.getMetadata().get("source");
            if (!source.equals(docSource)) {
                return false;
            }
            Object docOwnerObj = doc.getMetadata().get("owner");
            String docOwner = (docOwnerObj == null || String.valueOf(docOwnerObj).isBlank())
                    ? "default" : String.valueOf(docOwnerObj);
            if (!targetOwner.equals(docOwner)) {
                return false;
            }
            if (doc.getId() != null && !doc.getId().isBlank()) {
                removedIds.add(doc.getId());
            }
            return true;
        });
        if (removedAny) {
            rebuild();
            persist();
        }
        return removedIds;
    }

    public synchronized void rebuild() {
        List<Document> copy = List.copyOf(documents);
        Bm25Index nextIndex = new Bm25Index();
        nextIndex.build(copy.stream().map(Document::getText).toList());
        this.snapshot = new IndexSnapshot(copy, nextIndex);
    }

    /** BM25 关键词检索，返回按得分降序的文档。 */
    public List<Document> search(String query, int topK) {
        return search(query, topK, null);
    }

    /** 按会话 owner 隔离的 BM25 关键词检索（ownerId 为空时不过滤）。 */
    public List<Document> search(String query, int topK, String ownerId) {
        IndexSnapshot current = this.snapshot;
        double[] scores = current.bm25().scoreAll(query);
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < scores.length; i++) {
            if (scores[i] > 0 && matchesOwner(current.docs().get(i), ownerId)) {
                indices.add(i);
            }
        }
        indices.sort(Comparator.comparingDouble((Integer i) -> scores[i]).reversed());
        List<Document> result = new ArrayList<>();
        for (int i = 0; i < indices.size() && i < topK; i++) {
            result.add(current.docs().get(indices.get(i)));
        }
        return result;
    }

    public static boolean matchesOwner(Document doc, String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return true;
        }
        Object docOwnerObj = doc.getMetadata().get("owner");
        if (docOwnerObj == null || String.valueOf(docOwnerObj).isBlank()) {
            return "default".equals(ownerId);
        }
        return ownerId.equals(String.valueOf(docOwnerObj));
    }

    public List<Document> all() {
        return snapshot.docs();
    }

    public int size() {
        return snapshot.docs().size();
    }

    private void persist() {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            List<Map<String, Object>> out = new ArrayList<>();
            for (Document d : documents) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", d.getId());
                m.put("text", d.getText());
                m.put("metadata", d.getMetadata());
                out.add(m);
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), out);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            log.warn("DocumentStore 持久化失败: {}", e.toString());
        }
    }
}
