package com.example.docmind.service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.example.docmind.model.ResumeRecord;
import com.example.docmind.model.TargetJd;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * 简历与目标岗位 JD 的持久化仓库（本地 JSON 落盘）。
 */
@Service
public class ResumeStore {

    private static final Logger log = LoggerFactory.getLogger(ResumeStore.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Path DEFAULT_DIR = Path.of("data");

    private final Path resumeFile;
    private final Path jdFile;
    private final ObjectMapper mapper = new ObjectMapper();

    private final Map<String, ResumeRecord> resumes = new LinkedHashMap<>();
    private volatile TargetJd targetJd;

    @Autowired
    public ResumeStore() {
        this(DEFAULT_DIR);
    }

    public ResumeStore(Path dataDir) {
        this.resumeFile = dataDir.resolve("resumes.json");
        this.jdFile = dataDir.resolve("target_jd.json");
    }

    @PostConstruct
    public synchronized void load() {
        try {
            if (Files.exists(resumeFile)) {
                List<ResumeRecord> list = mapper.readValue(resumeFile.toFile(), new TypeReference<>() {});
                resumes.clear();
                for (ResumeRecord r : list) {
                    resumes.put(r.id(), r);
                }
                log.info("ResumeStore 载入 {} 份简历", resumes.size());
            }
        } catch (Exception e) {
            log.warn("ResumeStore 载入简历失败: {}", e.toString());
        }
        try {
            if (Files.exists(jdFile)) {
                this.targetJd = mapper.readValue(jdFile.toFile(), TargetJd.class);
                log.info("ResumeStore 载入目标岗位 JD: {}", targetJd.title());
            }
        } catch (Exception e) {
            log.warn("ResumeStore 载入目标 JD 失败: {}", e.toString());
        }
    }

    /**
     * 保存简历；若存在同名文件则覆盖更新，避免重复堆积。
     */
    public synchronized ResumeRecord saveResume(String filename, String content, int chunks) {
        String existingId = resumes.values().stream()
                .filter(r -> r.filename().equals(filename))
                .map(ResumeRecord::id)
                .findFirst()
                .orElse(null);

        String id = existingId != null ? existingId : UUID.randomUUID().toString().substring(0, 8);
        ResumeRecord record = new ResumeRecord(
                id,
                filename,
                LocalDateTime.now().format(FMT),
                content == null ? "" : content.trim(),
                chunks
        );
        resumes.put(id, record);
        persistResumes();
        return record;
    }

    public synchronized List<ResumeRecord> listResumes() {
        List<ResumeRecord> list = new ArrayList<>(resumes.values());
        // 最新上传的排前面
        java.util.Collections.reverse(list);
        return list;
    }

    public synchronized Optional<ResumeRecord> getResume(String id) {
        if (id == null || id.isBlank()) {
            return getLatestResume();
        }
        return Optional.ofNullable(resumes.get(id));
    }

    public synchronized Optional<ResumeRecord> getLatestResume() {
        ResumeRecord last = null;
        for (ResumeRecord r : resumes.values()) {
            last = r;
        }
        return Optional.ofNullable(last);
    }

    public synchronized boolean deleteResume(String id) {
        boolean removed = resumes.remove(id) != null;
        if (removed) {
            persistResumes();
        }
        return removed;
    }

    public synchronized TargetJd saveTargetJd(String title, String content) {
        String safeTitle = (title == null || title.isBlank()) ? "目标岗位" : title.trim();
        TargetJd jd = new TargetJd(
                safeTitle,
                content == null ? "" : content.trim(),
                LocalDateTime.now().format(FMT)
        );
        this.targetJd = jd;
        persistJd();
        return jd;
    }

    public Optional<TargetJd> getTargetJd() {
        return Optional.ofNullable(targetJd);
    }

    private void persistResumes() {
        writeAtomic(resumeFile, new ArrayList<>(resumes.values()));
    }

    private void persistJd() {
        writeAtomic(jdFile, targetJd);
    }

    private void writeAtomic(Path path, Object data) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            mapper.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), data);
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception e) {
            log.warn("持久化 {} 失败: {}", path, e.toString());
        }
    }
}
