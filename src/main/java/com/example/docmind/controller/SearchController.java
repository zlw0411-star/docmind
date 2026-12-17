package com.example.docmind.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.example.docmind.service.ResumeStore;
import com.example.docmind.service.RetrievalService;
import org.springframework.ai.document.Document;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 只做检索、不调大模型：用于调试混合检索 + Rerank 效果，而且不花钱。
 */
@RestController
@RequestMapping("/api")
public class SearchController {

    private final RetrievalService retrievalService;

    public SearchController(RetrievalService retrievalService) {
        this.retrievalService = retrievalService;
    }

    @GetMapping("/search")
    public List<Map<String, Object>> search(
            @RequestParam("q") String q,
            @RequestHeader(value = CareerController.SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        List<Document> docs = retrievalService.retrieve(q, ownerId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rank", i + 1);
            m.put("source", d.getMetadata().getOrDefault("source", ""));
            m.put("snippet", d.getText());
            out.add(m);
        }
        return out;
    }
}
