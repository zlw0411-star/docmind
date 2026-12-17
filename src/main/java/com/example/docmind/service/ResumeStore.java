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
import java.util.regex.Pattern;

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
 * 简历与目标岗位 JD 的持久化仓库（按会话 ownerId 隔离本地 JSON 落盘，防止公网部署时简历隐私串号）。
 */
@Service
public class ResumeStore {

    public static final String DEFAULT_OWNER = "default";

    private static final Logger log = LoggerFactory.getLogger(ResumeStore.class);
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Path DEFAULT_DIR = Path.of("data");
    private static final Pattern SAFE_OWNER = Pattern.compile("^[A-Za-z0-9_-]{4,64}$");

    private static class OwnerBucket {
        final Map<String, ResumeRecord> resumes = new LinkedHashMap<>();
        TargetJd targetJd;
        boolean loaded;
    }

    private final Path dataDir;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, OwnerBucket> buckets = new LinkedHashMap<>();

    @Autowired
    public ResumeStore() {
        this(DEFAULT_DIR);
    }

    public ResumeStore(Path dataDir) {
        this.dataDir = dataDir;
    }

    public static String normalizeOwner(String ownerId) {
        if (ownerId == null || ownerId.isBlank()) {
            return DEFAULT_OWNER;
        }
        String trimmed = ownerId.trim();
        return SAFE_OWNER.matcher(trimmed).matches() ? trimmed : DEFAULT_OWNER;
    }

    @PostConstruct
    public synchronized void load() {
        buckets.clear();
        ensureBucketLoaded(DEFAULT_OWNER);
    }

    public synchronized ResumeRecord saveResume(String filename, String content, int chunks) {
        return saveResume(DEFAULT_OWNER, filename, content, chunks);
    }

    /**
     * 保存简历；若同会话下存在同名文件则覆盖更新，避免重复堆积。
     */
    public synchronized ResumeRecord saveResume(String ownerId, String filename, String content, int chunks) {
        String owner = normalizeOwner(ownerId);
        OwnerBucket bucket = ensureBucketLoaded(owner);
        String existingId = bucket.resumes.values().stream()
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
        bucket.resumes.put(id, record);
        persistResumes(owner, bucket);
        return record;
    }

    public synchronized List<ResumeRecord> listResumes() {
        return listResumes(DEFAULT_OWNER);
    }

    public synchronized List<ResumeRecord> listResumes(String ownerId) {
        OwnerBucket bucket = ensureBucketLoaded(normalizeOwner(ownerId));
        List<ResumeRecord> list = new ArrayList<>(bucket.resumes.values());
        // 最新上传的排前面
        java.util.Collections.reverse(list);
        return list;
    }

    public synchronized Optional<ResumeRecord> getResume(String id) {
        return getResume(DEFAULT_OWNER, id);
    }

    public synchronized Optional<ResumeRecord> getResume(String ownerId, String id) {
        OwnerBucket bucket = ensureBucketLoaded(normalizeOwner(ownerId));
        if (id == null || id.isBlank()) {
            return getLatestResume(bucket);
        }
        return Optional.ofNullable(bucket.resumes.get(id));
    }

    public synchronized Optional<ResumeRecord> getLatestResume() {
        return getLatestResume(ensureBucketLoaded(DEFAULT_OWNER));
    }

    private Optional<ResumeRecord> getLatestResume(OwnerBucket bucket) {
        ResumeRecord last = null;
        for (ResumeRecord r : bucket.resumes.values()) {
            last = r;
        }
        return Optional.ofNullable(last);
    }

    public synchronized boolean deleteResume(String id) {
        return removeResume(DEFAULT_OWNER, id).isPresent();
    }

    public synchronized Optional<ResumeRecord> removeResume(String ownerId, String id) {
        String owner = normalizeOwner(ownerId);
        OwnerBucket bucket = ensureBucketLoaded(owner);
        ResumeRecord removed = bucket.resumes.remove(id);
        if (removed != null) {
            persistResumes(owner, bucket);
        }
        return Optional.ofNullable(removed);
    }

    public synchronized TargetJd saveTargetJd(String title, String content) {
        return saveTargetJd(DEFAULT_OWNER, title, content);
    }

    public synchronized TargetJd saveTargetJd(String ownerId, String title, String content) {
        String owner = normalizeOwner(ownerId);
        OwnerBucket bucket = ensureBucketLoaded(owner);
        String safeTitle = (title == null || title.isBlank()) ? "目标岗位" : title.trim();
        TargetJd jd = new TargetJd(
                safeTitle,
                content == null ? "" : content.trim(),
                LocalDateTime.now().format(FMT)
        );
        bucket.targetJd = jd;
        persistJd(owner, bucket);
        return jd;
    }

    public synchronized Optional<TargetJd> getTargetJd() {
        return getTargetJd(DEFAULT_OWNER);
    }

    public synchronized Optional<TargetJd> getTargetJd(String ownerId) {
        OwnerBucket bucket = ensureBucketLoaded(normalizeOwner(ownerId));
        return Optional.ofNullable(bucket.targetJd);
    }

    private OwnerBucket ensureBucketLoaded(String owner) {
        OwnerBucket bucket = buckets.computeIfAbsent(owner, k -> new OwnerBucket());
        if (bucket.loaded) {
            return bucket;
        }
        bucket.loaded = true;
        Path resumeFile = resumeFileOf(owner);
        Path jdFile = jdFileOf(owner);
        try {
            if (Files.exists(resumeFile)) {
                List<ResumeRecord> list = mapper.readValue(resumeFile.toFile(), new TypeReference<>() {});
                bucket.resumes.clear();
                for (ResumeRecord r : list) {
                    bucket.resumes.put(r.id(), r);
                }
                log.info("ResumeStore[{}] 载入 {} 份简历", owner, bucket.resumes.size());
            }
        } catch (Exception e) {
            log.warn("ResumeStore[{}] 载入简历失败: {}", owner, e.toString());
        }
        try {
            if (Files.exists(jdFile)) {
                bucket.targetJd = mapper.readValue(jdFile.toFile(), TargetJd.class);
                log.info("ResumeStore[{}] 载入目标岗位 JD: {}", owner, bucket.targetJd.title());
            }
        } catch (Exception e) {
            log.warn("ResumeStore[{}] 载入目标 JD 失败: {}", owner, e.toString());
        }
        return bucket;
    }

    private Path ownerDir(String owner) {
        return DEFAULT_OWNER.equals(owner) ? dataDir : dataDir.resolve("sessions").resolve(owner);
    }

    private Path resumeFileOf(String owner) {
        return ownerDir(owner).resolve("resumes.json");
    }

    private Path jdFileOf(String owner) {
        return ownerDir(owner).resolve("target_jd.json");
    }

    private void persistResumes(String owner, OwnerBucket bucket) {
        writeAtomic(resumeFileOf(owner), new ArrayList<>(bucket.resumes.values()));
    }

    private void persistJd(String owner, OwnerBucket bucket) {
        writeAtomic(jdFileOf(owner), bucket.targetJd);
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
