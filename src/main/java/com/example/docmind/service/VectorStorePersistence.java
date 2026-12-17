package com.example.docmind.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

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
    public synchronized void load() {
        if (vectorStore instanceof SimpleVectorStore simple && Files.exists(FILE)) {
            try {
                simple.load(FILE.toFile());
                log.info("向量库已从 {} 载入", FILE);
            } catch (Exception e) {
                log.warn("向量库载入失败: {}", e.toString());
            }
        }
    }

    public synchronized void save() {
        if (vectorStore instanceof SimpleVectorStore simple) {
            try {
                if (FILE.getParent() != null) {
                    Files.createDirectories(FILE.getParent());
                }
                Path tmp = FILE.resolveSibling(FILE.getFileName() + ".tmp");
                simple.save(tmp.toFile());
                Files.move(tmp, FILE, StandardCopyOption.REPLACE_EXISTING);
                log.info("向量库已原子保存到 {}", FILE);
            } catch (Exception e) {
                log.warn("向量库保存失败: {}", e.toString());
            }
        }
    }

    public boolean isFileBacked() {
        return vectorStore instanceof SimpleVectorStore;
    }
}
