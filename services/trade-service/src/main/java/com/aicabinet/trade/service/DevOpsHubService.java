package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DevOpsHubDto;
import com.aicabinet.common.dto.DevOpsSonarScanDto;
import com.aicabinet.common.dto.DevOpsToolDto;
import com.aicabinet.common.http.OutboundHttp;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@Service
public class DevOpsHubService {

    private static final Logger log = LoggerFactory.getLogger(DevOpsHubService.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(3);
    private static final Duration GITHUB_TIMEOUT = Duration.ofSeconds(20);
    private static final String SONAR_SCAN_LOCK = "devops:sonar:scan";

    // 健康检查不跟随重定向：跳到登录页/后台首页的 302 此前被判「在线」假绿
    private final HttpClient httpClient = OutboundHttp.jdk(OutboundHttp.CONNECT_HUB_MS)
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private final HttpClient githubHttpClient = OutboundHttp.jdk(OutboundHttp.CONNECT_HUB_MS)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final DistributedLockService distributedLockService;

    @Value("${aicabinet.devops.enabled:true}")
    private boolean enabled;

    @Value("${aicabinet.devops.grafana-url:http://localhost:13000}")
    private String grafanaUrl;

    @Value("${aicabinet.devops.grafana-health-url:http://localhost:13000}")
    private String grafanaHealthUrl;

    @Value("${aicabinet.devops.prometheus-url:http://localhost:9090}")
    private String prometheusUrl;

    @Value("${aicabinet.devops.prometheus-health-url:http://localhost:9090}")
    private String prometheusHealthUrl;

    @Value("${aicabinet.devops.github-url:https://github.com}")
    private String githubUrl;

    @Value("${aicabinet.devops.github-repo:chanwenxiang/ai-cabient}")
    private String githubRepo;

    @Value("${aicabinet.devops.github-token:}")
    private String githubToken;

    @Value("${aicabinet.devops.github-actions-workflow:sonar.yml}")
    private String githubActionsWorkflow;

    @Value("${aicabinet.devops.github-actions-ref:dev}")
    private String githubActionsRef;

    @Value("${aicabinet.devops.github-actions-url:}")
    private String githubActionsUrl;

    @Value("${aicabinet.devops.sonar-url:http://localhost:19002}")
    private String sonarUrl;

    @Value("${aicabinet.devops.sonar-health-url:http://localhost:19002}")
    private String sonarHealthUrl;

    @Value("${aicabinet.devops.grafana-embed-path:/devops/grafana/d/ai-cabinet-overview/ai-cabinet-overview?orgId=1&kiosk=tv&theme=light}")
    private String grafanaEmbedPath;

    public DevOpsHubService(DistributedLockService distributedLockService) {
        this.distributedLockService = distributedLockService;
    }

    public DevOpsHubDto getHub() {
        if (!enabled) {
            return new DevOpsHubDto(List.of(), null, null);
        }
        List<DevOpsToolDto> tools = new ArrayList<>();
        tools.add(tool("grafana", "Grafana", "业务指标与告警看板", grafanaUrl, grafanaEmbedPath, grafanaHealthUrl, "/api/health"));
        tools.add(tool("prometheus", "Prometheus", "指标采集与查询", prometheusUrl, null, prometheusHealthUrl, "/-/ready"));
        tools.add(tool("sonarqube", "SonarQube", "代码质量与覆盖率", sonarUrl, null, sonarHealthUrl, "/api/system/status"));
        tools.add(tool("github", "GitHub Actions", "CI 测试与 Sonar 扫描", resolveGithubActionsUrl(), null, null, null));
        return new DevOpsHubDto(tools, githubUrl, grafanaEmbedPath);
    }

    /**
     * 通过 GitHub Actions workflow_dispatch 排队一次 Sonar 全量扫描（异步，立即返回）。
     */
    public DevOpsSonarScanDto triggerSonarScan(Long operatorId) {
        if (!enabled) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "运维中心未启用，请联系运维确认");
        }
        if (githubToken == null || githubToken.isBlank()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "代码质量扫描未配置，请联系运维开通后再试");
        }
        String workflow = blankToDefault(githubActionsWorkflow, "sonar.yml");
        String ref = blankToDefault(githubActionsRef, "dev");
        if (!distributedLockService.tryLock(SONAR_SCAN_LOCK, 90, 0)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "代码质量扫描已在排队，请稍后再试");
        }
        boolean dispatched = false;
        try {
            String actionsUrl = resolveGithubActionsUrl();
            dispatchGithubWorkflow(workflow, ref);
            dispatched = true;
            // 本机/内网地址不下发给浏览器：远程打开必指向访问者自己的电脑。
            String dashboard = isNonPublicUrl(sonarUrl) ? null
                    : trimSlash(sonarUrl) + "/dashboard?id=ai-cabinet-dev";
            log.info("DevOps Sonar scan queued via GitHub Actions operatorId={} workflow={} ref={} traceId=n/a",
                    operatorId, workflow, ref);
            return new DevOpsSonarScanDto(
                    true,
                    workflow,
                    actionsUrl,
                    actionsUrl,
                    dashboard,
                    "已提交代码质量扫描，完成后可在代码质量工具查看结果。");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("DevOps Sonar scan dispatch interrupted operatorId={}", operatorId);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "触发代码质量扫描失败，请稍后重试或联系运维", ex);
        } catch (ResponseStatusException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("DevOps Sonar scan dispatch failed operatorId={} cause={}", operatorId,
                    safeMessage(ex));
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "触发代码质量扫描失败，请稍后重试或联系运维", ex);
        } finally {
            if (!dispatched) {
                distributedLockService.unlock(SONAR_SCAN_LOCK);
            }
        }
    }

    private void dispatchGithubWorkflow(String workflow, String ref) throws IOException, InterruptedException {
        String repo = blankToDefault(githubRepo, "chanwenxiang/ai-cabient");
        String encodedWorkflow = URLEncoder.encode(workflow, StandardCharsets.UTF_8).replace("+", "%20");
        String path = "https://api.github.com/repos/" + repo + "/actions/workflows/" + encodedWorkflow + "/dispatches";
        String body = "{\"ref\":\"" + escapeJson(ref) + "\",\"inputs\":{\"ref\":\"" + escapeJson(ref) + "\"}}";
        HttpRequest request = HttpRequest.newBuilder(URI.create(path))
                .timeout(GITHUB_TIMEOUT)
                .header("Authorization", "Bearer " + githubToken.trim())
                .header("Accept", "application/vnd.github+json")
                .header("X-GitHub-Api-Version", "2022-11-28")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> response = githubHttpClient.send(request, HttpResponse.BodyHandlers.ofString());
        int code = response.statusCode();
        if (code == 401 || code == 403) {
            log.warn("DevOps Sonar scan dispatch auth failed httpStatus={}", code);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "代码质量扫描授权失效，请联系运维重新开通");
        }
        if (code == 404) {
            log.warn("DevOps Sonar scan workflow not found workflow={} repo={}", workflow, repo);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "代码质量扫描任务未配置，请联系运维确认");
        }
        if (code != 204) {
            String hint = response.body() == null ? "" : response.body();
            log.warn("DevOps Sonar scan dispatch failed httpStatus={} body={}", code,
                    truncate(hint, 120));
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    "触发代码质量扫描失败，请稍后重试或联系运维");
        }
    }

    private String resolveGithubActionsUrl() {
        if (githubActionsUrl != null && !githubActionsUrl.isBlank()) {
            return githubActionsUrl.trim();
        }
        String repo = blankToDefault(githubRepo, "chanwenxiang/ai-cabient");
        String workflow = blankToDefault(githubActionsWorkflow, "sonar.yml");
        return "https://github.com/" + repo + "/actions/workflows/" + workflow;
    }

    private DevOpsToolDto tool(
            String id,
            String name,
            String description,
            String baseUrl,
            String embedUrl,
            String healthBaseUrl,
            String healthPath) {
        boolean online = healthPath != null && ping(healthBaseUrl, healthPath);
        // 本机/内网地址只供服务端健康检查，绝不下发浏览器：远程打开会指向访问者自己的电脑，
        // 且暴露内部部署口径。未配置公网入口时明确标注仅内网，前端据此隐藏打开按钮。
        boolean nonPublic = isNonPublicUrl(baseUrl);
        String publicUrl = nonPublic ? "" : sanitizePublicUrl(baseUrl);
        String hint;
        if (online && nonPublic) {
            hint = "在线（仅内网）";
        } else if (online) {
            hint = "在线";
        } else if (healthPath == null) {
            hint = "外部链接";
        } else if (nonPublic) {
            hint = "未配置远程入口";
        } else {
            hint = "未检测到服务";
        }
        return new DevOpsToolDto(id, name, description, publicUrl, embedUrl, online, hint);
    }

    static boolean isNonPublicUrl(String url) {
        if (url == null || url.isBlank()) {
            return true;
        }
        String host;
        try {
            host = URI.create(url.trim()).getHost();
        } catch (IllegalArgumentException ex) {
            return true;
        }
        if (host == null || host.isBlank()) {
            return true;
        }
        String h = host.toLowerCase();
        // IPv6 字面量 URI.getHost() 带方括号（如 [fd00::1]）：先剥括号再判 ULA/链路本地/环回
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        // IPv6 字面量 URI.getHost() 带方括号（如 [fd00::1]）：先剥括号再判 ULA/链路本地/环回
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        // IPv6 字面量 URI.getHost() 带方括号（如 [fd00::1]）：先剥括号再判 ULA/链路本地/环回
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        // IPv6 字面量 URI.getHost() 带方括号（如 [fd00::1]）：先剥括号再判 ULA/链路本地/环回
        if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
            h = h.substring(1, h.length() - 1);
        }
        if (h.equals("localhost") || h.equals("::1") || h.equals("0.0.0.0")
                || h.endsWith(".local") || h.endsWith(".internal") || h.endsWith(".lan")
                || h.endsWith(".home") || h.endsWith(".corp") || h.endsWith(".intranet")
                || h.endsWith(".localdomain")) {
            return true;
        }
        if (!h.contains(".") && !h.contains(":")) {
            return true;
        }
        if (h.startsWith("fc") || h.startsWith("fd") || h.matches("fe[89ab].*")) {
            return true;
        }
        if (h.startsWith("127.") || h.startsWith("10.") || h.startsWith("192.168.")
                || h.startsWith("169.254.")) {
            return true;
        }
        if (h.startsWith("100.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 64 && second <= 127;
                } catch (NumberFormatException ex) {
                    return true;
                }
            }
        }
        if (h.startsWith("172.")) {
            String[] parts = h.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ex) {
                    return true;
                }
            }
        }
        return false;
    }

    static String sanitizePublicUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        try {
            URI uri = URI.create(url.trim());
            if (uri.getUserInfo() == null) {
                return url.trim();
            }
            return new URI(uri.getScheme(), null, uri.getHost(), uri.getPort(),
                    uri.getPath(), uri.getQuery(), uri.getFragment()).toString();
        } catch (Exception ex) {
            return "";
        }
    }

    private boolean ping(String baseUrl, String path) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return false;
        }
        try {
            String normalized = trimSlash(baseUrl);
            URI uri = URI.create(normalized + path);
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return false;
            }
            if (path.contains("/api/system/status")) {
                String body = response.body() == null ? "" : response.body();
                return body.contains("\"UP\"");
            }
            return true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.debug("DevOps health check failed path={} error={}", path, ex.getClass().getSimpleName());
            return false;
        }
    }

    private static String trimSlash(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String blankToDefault(String value, String def) {
        return value == null || value.isBlank() ? def : value.trim();
    }

    private static String safeMessage(Exception ex) {
        String msg = ex.getMessage();
        if (msg == null || msg.isBlank()) {
            return ex.getClass().getSimpleName();
        }
        return msg.length() > 180 ? msg.substring(0, 180) + "…" : msg;
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}
