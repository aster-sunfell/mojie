package com.mojie.config;

import static com.mojie.common.model.JsonSupport.*;

import com.mojie.agent.model.ModelApiConfig;
import com.mojie.agent.repository.jdbc.*;
import com.mojie.agent.service.port.ModelGateway;
import com.mojie.common.pagination.PageCursor;
import com.mojie.common.security.UserScope;
import com.mojie.common.transaction.TransactionRunner;
import com.mojie.conversation.repository.jdbc.JdbcConversationRepository;
import com.mojie.conversation.repository.jdbc.JdbcTitleJobRepository;
import com.mojie.conversation.service.*;
import com.mojie.infrastructure.model.LocalTokenizers;
import com.mojie.infrastructure.model.ProviderRuntime;
import com.mojie.infrastructure.runtime.ConversationTitleWorker;
import com.mojie.infrastructure.skill.*;
import com.mojie.skill.repository.jdbc.JdbcSkillRepository;
import com.mojie.skill.service.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;

@Configuration
@org.springframework.scheduling.annotation.EnableScheduling
public class ConversationConfiguration {
  @Bean(destroyMethod = "close")
  S3Objects skillObjects(@Value("${mojie.s3.endpoint}") URI endpoint,
      @Value("${mojie.s3.bucket}") String bucket, @Value("${mojie.s3.access-key}") String access,
      @Value("${mojie.s3.secret-key}") String secret) {
    return new S3Objects(endpoint, bucket, access, secret);
  }

  @Bean
  SkillService skillService(DataSource db, TransactionRunner tx, PageCursor cursor, S3Objects objects) {
    return new SkillService(new JdbcSkillRepository(db), new ObjectSkillStorage(objects), tx, cursor);
  }

  public static final class SkillStartup {
    private final SkillService skills;

    public SkillStartup(SkillService s) {
      skills = s;
    }

    public void start() {
      UserScope.runMaintenance(
          () -> {
            skills.recover();
            skills.maintain();
          });
    }
  }

  @Bean(initMethod = "start")
  SkillStartup skillStartup(SkillService skills, StartupLifecycle startup) {
    return new SkillStartup(skills);
  }

  public static final class FileMaintenance {
    private final SkillService skills;

    public FileMaintenance(SkillService s) {
      skills = s;
    }

    @org.springframework.scheduling.annotation.Scheduled(
        initialDelay = 3600000,
        fixedDelay = 3600000)
    public void clean() {
      UserScope.runMaintenance(skills::maintain);
    }
  }

  @Bean
  FileMaintenance fileMaintenance(SkillService s) {
    return new FileMaintenance(s);
  }

  @Bean(initMethod = "start", destroyMethod = "close")
  ConversationTitleWorker conversationTitleWorker(
      DataSource db, TransactionRunner tx, ProviderRuntime runtime, StartupLifecycle startup) {
    var titles = new TitleJobService(
        new JdbcTitleJobRepository(db),
        tx,
        (input, request) ->
            runtime.callSnapshot(
                UUID.fromString(input.providerId()), input.providerRevision(), request));
    return new ConversationTitleWorker(titles);
  }

  @Bean(destroyMethod = "close")
  LocalTokenizers localTokenizers(@Value("${MOJIE_TOKENIZER_DIR:}") String directory) {
    return new LocalTokenizers(directory.isBlank() ? null : Path.of(directory));
  }

  @Bean
  ConversationService conversationService(
      DataSource db,
      TransactionRunner tx,
      PageCursor cursor,
      ContentConfiguration.Services content,
      AgentConfiguration.Services agent,
      SkillService skills,
      ProviderRuntime runtime,
      LocalTokenizers tokenizers) {
    return createConversationService(
        db, tx, cursor, content, agent, skills, runtime::config, runtime, runtime::metadata, tokenizers);
  }

  ConversationService createConversationService(
      DataSource db,
      TransactionRunner tx,
      PageCursor cursor,
      ContentConfiguration.Services content,
      AgentConfiguration.Services agent,
      SkillService skills,
      ModelApiConfig modelConfig,
      ModelGateway model,
      Supplier<Map<String, Object>> metadata) {
    return createConversationService(
        db, tx, cursor, content, agent, skills, () -> modelConfig, model, metadata, id -> TokenCounter.ESTIMATE);
  }

  ConversationService createConversationService(
      DataSource db,
      TransactionRunner tx,
      PageCursor cursor,
      ContentConfiguration.Services content,
      AgentConfiguration.Services agent,
      SkillService skills,
      Supplier<ModelApiConfig> modelConfig,
      ModelGateway model,
      Supplier<Map<String, Object>> metadata,
      TokenCounter.Resolver tokenizers) {
    var repository = new JdbcConversationRepository(db);
    var event = new JdbcReplyJobEventRepository(db);
    var tools = new SkillTools(skills, replyJobId -> {
      var context = repository.replyJobContext(replyJobId);
      return context != null && context.conversationId() != null;
    });
    agent
        .replyJobs()
        .conversationRuntime(new ContextBuilder(repository, tools, model, agent.trace(), tx));
    Map<String, Object> config = new LinkedHashMap<>();
    config.put("maxOutputTokens", 16000);
    config.put("maxModelCalls", 16);
    config.put("maxToolCalls", 32);
    config.put("maxToolTextCodePoints", 120000);
    config.put("jobTimeoutSeconds", 300);
    var contentTools =
        com.mojie.agent.service.tool.ContentTools.all(
            agent.toolContent(),
            System.getenv()
                .getOrDefault("MOJIE_CURSOR_SIGNING_KEY", "mojie-local-dev-cursor-key-change-me")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var schemas = new ArrayList<ModelGateway.ToolSpec>();
    contentTools.forEach(t -> schemas.add(t.spec()));
    tools.tools().forEach(t -> schemas.add(t.spec()));
    return new ConversationService(
        repository,
        new JdbcReplyJobRepository(db),
        new JdbcReplyJobTraceRepository(db),
        event,
        content.access(),
        skills,
        content.proposals(),
        tx,
        cursor,
        () -> modelConfig.get().modelId(),
        () -> {
          Map<String, Object> snapshot = new LinkedHashMap<>(config);
          ModelApiConfig selected = modelConfig.get();
          snapshot.put("apiPath", selected.apiPath());
          if (selected.configured()) {
            snapshot.put("baseUrl", selected.baseUrl());
            snapshot.putAll(metadata.get());
          }
          return Map.copyOf(snapshot);
        },
        encode(schemas),
        () -> modelConfig.get().configured(),
        tokenizers);
  }
}
