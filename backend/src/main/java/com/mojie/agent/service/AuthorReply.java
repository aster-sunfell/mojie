package com.mojie.agent.service;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.mojie.agent.model.*;
import com.mojie.common.model.JsonSupport;
import com.mojie.proposal.service.ProposalReviewService;
import java.time.Duration;
import java.time.Instant;
import java.util.*;

/** Explicit wire types for author clients. Raw protocol objects never enter these records. */
public final class AuthorReply {
  private AuthorReply() {}

  public record Snapshot(
      String id,
      String status,
      boolean cancelRequested,
      long lastEventSeq,
      String analysis,
      String finishedAt,
      String failureMessage,
      Long processDurationMs,
      List<Activity> activities,
      Draft output,
      List<Proposal> proposals) {}

  public record Draft(String id, String text) {}

  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  public record Activity(
      String id, String kind, String status, String text, List<String> details) {}

  public record Proposal(
      String proposalId,
      String targetType,
      String targetTitle,
      String operation,
      String targetChapterId,
      String targetSettingId,
      String proposalStatus,
      Long remainingItemCount) {}

  public record Summary(
      String id,
      String status,
      String instruction,
      String createdAt,
      String proposalId,
      String failureMessage) {}

  static String publicId(String job, String key) {
    return JsonSupport.hash(job + "/" + key).substring(0, 32);
  }

  static Snapshot project(
      ReplyJobSnapshot job,
      List<ReplyJobActivity> comments,
      List<ReplyJobStep> steps,
      ReplyJobOutput latest,
      List<ReplyJobProposal> proposals) {
    var byCall = new TreeMap<Integer, List<Activity>>();
    for (var comment : comments) {
      var activity =
          new Activity(
              publicId(job.id(), "text/" + comment.modelCallIndex()),
              "commentary",
              null,
              comment.text(),
              List.of());
      byCall.computeIfAbsent(comment.modelCallIndex(), ignored -> new ArrayList<>()).add(activity);
    }
    var loadedSkills = new HashSet<String>();
    var chapterTitles = new HashMap<String, String>();
    for (var step : steps) {
      JsonNode args = node(step.args()), data = node(step.result()).path("data");
      String skill = args.path("skillId").asText("");
      if ("read_skill_file".equals(step.toolName())
          && loadedSkills.contains(skill)
          && "SUCCEEDED".equals(step.status())) continue;
      if ("read_skill".equals(step.toolName()) && "SUCCEEDED".equals(step.status()))
        loadedSkills.add(skill);
      String chapterId = args.path("chapterId").asText("");
      if ("read_chapter".equals(step.toolName())
          && "SUCCEEDED".equals(step.status())
          && data.path("title").isTextual())
        chapterTitles.put(chapterId, data.get("title").textValue());
      Activity activity = tool(job.id(), step, args, data, chapterTitles.get(chapterId));
      byCall.computeIfAbsent(step.modelCallIndex(), ignored -> new ArrayList<>()).add(activity);
    }
    var activities = byCall.values().stream().flatMap(List::stream).toList();
    Draft draft = null;
    if (!"SUCCEEDED".equals(job.status())
        && latest != null
        && comments.stream().noneMatch(c -> c.modelCallIndex() == latest.modelCallIndex()))
      draft = new Draft(publicId(job.id(), "text/" + latest.modelCallIndex()), latest.text());
    Long duration = null;
    if (!activities.isEmpty() && job.startedAt() != null && job.finalAnswerStartedAt() != null) {
      long ms =
          Duration.between(
                  Instant.parse(job.startedAt()), Instant.parse(job.finalAnswerStartedAt()))
              .toMillis();
      if (ms >= 0) duration = ms;
    }
    return new Snapshot(
        job.id(),
        job.status(),
        job.cancelRequested(),
        job.lastEventSeq(),
        job.analysis(),
        job.finishedAt(),
        failure(job.status(), job.errorCode()),
        duration,
        activities,
        draft,
        proposals.stream()
            .map(
                p ->
                    new Proposal(
                        p.proposalId(),
                        p.targetType(),
                        p.targetTitle(),
                        p.operation(),
                        p.targetChapterId(),
                        p.targetSettingId(),
                        p.proposalStatus(),
                        ProposalReviewService.remaining(
                            p.targetType(),
                            p.operation(),
                            p.proposalStatus(),
                            p.baseContent(),
                            p.proposedContent(),
                            p.reviewDecisions())))
            .toList());
  }

  private static JsonNode node(JsonNode n) {
    return n == null ? MissingNode.getInstance() : n;
  }

  private static String named(String title, String fallback) {
    return title == null || title.isBlank() ? fallback : "《" + title + "》";
  }

  private static Activity tool(
      String job, ReplyJobStep step, JsonNode args, JsonNode data, String chapter) {
    String kind, action;
    List<String> details = new ArrayList<>();
    boolean success = "SUCCEEDED".equals(step.status());
    switch (step.toolName()) {
      case "read_project" -> {
        kind = "readProject";
        action = "查阅" + named(data.path("title").textValue(), "作品信息");
      }
      case "read_chapter" -> {
        kind = "readChapter";
        action = "阅读" + named(chapter != null ? chapter : step.displayTitle(), "章节");
      }
      case "read_settings" -> {
        kind = "readSettings";
        if (success && data.path("settings").isArray())
          for (JsonNode item : data.path("settings"))
            if (item.path("title").isTextual()) details.add(item.get("title").textValue());
        action = "查阅设定";
        if (details.size() == 1) {
          action += "：" + details.getFirst();
          details.clear();
        } else if (!details.isEmpty()) action = "查阅 " + details.size() + " 条设定";
      }
      case "search_chapters", "search_settings" -> {
        boolean chapters = step.toolName().equals("search_chapters");
        kind = chapters ? "searchChapters" : "searchSettings";
        action = chapters ? "搜索章节" : "搜索设定";
        String keyword = args.path("keyword").textValue();
        if (keyword != null
            && !keyword.isBlank()
            && keyword.codePointCount(0, keyword.length()) <= 128) action += "：“" + keyword + "”";
        JsonNode hits = data.path(chapters ? "matches" : "items");
        if (success && hits.isArray())
          action += hits.isEmpty() ? " · 本次未找到匹配" : " · 本次找到 " + hits.size() + " 处匹配";
      }
      case "list_chapters" -> {
        kind = "listChapters";
        action = "查看章节目录";
      }
      case "list_settings" -> {
        kind = "listSettings";
        String type =
            switch (args.path("type").asText("")) {
              case "CHARACTER" -> "人物";
              case "WORLD" -> "世界观";
              case "RULE" -> "写作约束";
              default -> "";
            };
        action = "查看" + type + "设定目录";
      }
      case "propose_chapter_edit", "propose_setting_edit" -> {
        boolean chapters = step.toolName().equals("propose_chapter_edit");
        kind = chapters ? "chapterSuggestion" : "settingSuggestion";
        String title = args.path("proposedTitle").textValue();
        if (title == null || title.codePointCount(0, title.length()) > 120)
          title = chapter != null ? chapter : step.displayTitle();
        action = "整理" + named(title, chapters ? "章节" : "设定") + "的修改建议";
      }
      case "read_skill", "read_skill_file" -> {
        kind = "skill";
        action = "载入" + named(step.displayTitle(), "Skill") + "指导";
      }
      default -> {
        kind = "activity";
        action = "处理请求";
      }
    }
    String prefix =
        switch (step.status()) {
          case "STARTED" -> "正在";
          case "SUCCEEDED" -> "已";
          case "ABORTED" -> "已停止：";
          default -> "未完成：";
        };
    if ("FAILED".equals(step.status())) details.add(failure("FAILED", step.errorCode()));
    return new Activity(
        publicId(job, "activity/" + step.toolExecutionId()),
        kind,
        step.status(),
        prefix + action,
        details);
  }

  static String failure(String status, String code) {
    if (!"FAILED".equals(status)) return null;
    return switch (Objects.toString(code, "")) {
      case "VERSION_CONFLICT" -> "内容已更新，这次修改建议未能生成。";
      case "RESOURCE_NOT_FOUND" -> "相关内容已不可用。";
      case "MODEL_TIMEOUT", "SEARCH_TIMEOUT", "READ_TIMEOUT", "REPLY_JOB_TIMEOUT" -> "本次处理超时。";
      case "MODEL_RATE_LIMITED", "MODEL_NETWORK_ERROR", "MODEL_UPSTREAM_ERROR" -> "服务暂时不可用。";
      case "MODEL_PAYMENT_REQUIRED" -> "模型账户余额或付费权限不足。";
      case "SKILL_GUIDANCE_REQUIRED" -> "未能读取本次引用的 Skill 指导。";
      case "MODEL_REFUSED" -> "助手无法完成这项请求。";
      default -> "这次处理未能完成。";
    };
  }
}
