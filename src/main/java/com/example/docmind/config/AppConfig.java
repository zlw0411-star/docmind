package com.example.docmind.config;

import java.net.http.HttpClient;
import java.time.Duration;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.ai.chat.memory.MessageWindowChatMemory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SimpleVectorStore;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.boot.web.reactive.function.client.WebClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.reactive.JdkClientHttpConnector;

@Configuration
public class AppConfig {

    /**
     * 强制使用 HTTP/1.1 与合理连接超时，避免 JDK HttpClient 默认 HTTP/2 与阿里云百炼流式网关发生 Connection reset。
     */
    @Bean
    public WebClientCustomizer http11WebClientCustomizer() {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        return builder -> builder.clientConnector(new JdkClientHttpConnector(httpClient));
    }

    @Bean
    public RestClientCustomizer http11RestClientCustomizer() {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(15))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(90));
        return builder -> builder.requestFactory(factory);
    }

    /**
     * 默认（非 pgvector）用内存向量库 + 文件持久化（见 VectorStorePersistence）。
     * 使用 --spring.profiles.active=pgvector 时由 pgvector starter 自动装配，此处不创建。
     */
    @Bean
    @Profile("!pgvector")
    public VectorStore vectorStore(EmbeddingModel embeddingModel) {
        return SimpleVectorStore.builder(embeddingModel).build();
    }

    /**
     * 多轮会话记忆：保留最近 20 条消息。
     */
    @Bean
    public ChatMemory chatMemory() {
        return MessageWindowChatMemory.builder()
                .maxMessages(20)
                .build();
    }

    @Bean
    public ChatClient chatClient(ChatClient.Builder builder) {
        return builder.build();
    }
}
