package com.example.docmind.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

/**
 * 向量库本地持久化：默认 SimpleVectorStore 会存到 data/vectorstore.json，
 * 重启自动载入。若使用 pgvector（profile=pgvector），此处自动跳过（数据库本身持久化）。
 */
@Component
public class VectorStorePersistence {

    private static final Logger log = LoggerFactory.getLogger(VectorStorePersistence.class);
    private static final Path FILE = Path.of("data", "vectorstore.json");

    private final VectorStore vectorStore;

    public VectorStorePersistence(VectorStore vectorStore) {
        this.vectorStore = vectorStore;
    }

    @PostConstruct
    public void load() {
        if (vectorStore instanceof SimpleVectorStore simple && Files.exists(FILE)) {
            try {
                simple.load(FILE.toFile());
                log.info("向量库已从 {} 载入", FILE);
            } catch (Exception e) {
                log.warn("向量库载入失败: {}", e.toString());
            }
        }
    }

    public void save() {
        if (vectorStore instanceof SimpleVectorStore simple) {
            try {
                Files.createDirectories(FILE.getParent());
                simple.save(FILE.toFile());
                log.info("向量库已保存到 {}", FILE);
            } catch (Exception e) {
                log.warn("向量库保存失败: {}", e.toString());
            }
        }
    }

    public boolean isFileBacked() {
        return vectorStore instanceof SimpleVectorStore;
    }
}
