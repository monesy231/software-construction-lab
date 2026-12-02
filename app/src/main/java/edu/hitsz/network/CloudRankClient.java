package edu.hitsz.network;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import edu.hitsz.application.GameDifficulty;
import edu.hitsz.score.ScoreRecord;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 云端全服排行榜客户端：按实验五讲义与 HTTPDemo 推荐结构，全局复用单例 OkHttpClient，
 * 通过 enqueue() 在子线程发起 GET / POST JSON 请求，Gson 解析后切回主线程 Executor 回调 UI。
 */
public final class CloudRankClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Type RANK_LIST_TYPE = new TypeToken<List<CloudRankItem>>() { }.getType();
    private static final int DEFAULT_LIMIT = 50;
    // 单次 /api/ranks/sync 分片大小：远低于服务端 200 条与 128KB 请求体上限。
    public static final int SYNC_CHUNK_SIZE = 100;

    // 全局复用同一个 OkHttpClient 实例，共享连接池与调度线程池（实验五讲义推荐）。
    private static final OkHttpClient CLIENT = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build();

    private static final Gson GSON = new Gson();

    private CloudRankClient() {
    }

    public interface ResultCallback<T> {
        void onSuccess(T result);

        void onFailure(String errorMessage);
    }

    public record UploadResult(boolean inserted, long serverId) {
    }

    public record SyncResult(int synced, int skipped) {
    }

    /** 可取消的分片批量同步任务句柄，供页面销毁时中止后续分片。 */
    public static final class SyncTask {
        private volatile boolean cancelled;
        private volatile Call currentCall;

        public void cancel() {
            cancelled = true;
            Call call = currentCall;
            if (call != null) {
                call.cancel();
            }
        }

        boolean isCancelled() {
            return cancelled;
        }

        void setCurrentCall(Call call) {
            this.currentCall = call;
            if (cancelled && call != null) {
                call.cancel();
            }
        }

        void dispatch(Executor executor, Runnable callback) {
            executor.execute(() -> {
                // 切换线程期间任务仍可取消，执行回调前再检查一次。
                if (!cancelled) {
                    callback.run();
                }
            });
        }
    }

    /** GET /api/ranks?difficulty=XXX&limit=50 拉取对应难度的云端全服排行榜。 */
    public static Call fetchRanks(String baseUrl, GameDifficulty difficulty,
                                  Executor callbackExecutor,
                                  ResultCallback<List<ScoreRecord>> callback) {
        String url = trimTrailingSlash(baseUrl)
                + "/api/ranks?difficulty=" + difficulty.name()
                + "&limit=" + DEFAULT_LIMIT;
        Request request = new Request.Builder()
                .url(url)
                .get()
                .build();
        Call call = CLIENT.newCall(request);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                dispatchFailure(callbackExecutor, callback, formatNetworkError(e));
            }

            @Override
            public void onResponse(Call c, Response rawResponse) {
                try (Response response = rawResponse) {
                    String bodyStr = readBodyString(response);
                    if (!response.isSuccessful()) {
                        dispatchFailure(callbackExecutor, callback,
                                "HTTP " + response.code() + ": " + extractMessage(bodyStr));
                        return;
                    }
                    List<CloudRankItem> items = GSON.fromJson(bodyStr, RANK_LIST_TYPE);
                    List<ScoreRecord> records = new ArrayList<>();
                    if (items != null) {
                        for (CloudRankItem item : items) {
                            if (item != null) {
                                records.add(item.toScoreRecord());
                            }
                        }
                    }
                    callbackExecutor.execute(() -> callback.onSuccess(records));
                } catch (IOException e) {
                    // 收到响应头后读响应体仍可能失败，OkHttp 此时不会再调用 onFailure。
                    onFailure(c, e);
                } catch (JsonSyntaxException e) {
                    dispatchFailure(callbackExecutor, callback, "榜单数据解析失败");
                }
            }
        });
        return call;
    }

    /** POST /api/ranks 上传单条成绩到云端全服排行榜。 */
    public static Call uploadRank(String baseUrl, CloudRankItem item,
                                  Executor callbackExecutor,
                                  ResultCallback<UploadResult> callback) {
        String url = trimTrailingSlash(baseUrl) + "/api/ranks";
        RequestBody body = RequestBody.create(GSON.toJson(item), JSON);
        Request request = new Request.Builder()
                .url(url)
                .post(body)
                .build();
        Call call = CLIENT.newCall(request);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                dispatchFailure(callbackExecutor, callback, formatNetworkError(e));
            }

            @Override
            public void onResponse(Call c, Response rawResponse) {
                try (Response response = rawResponse) {
                    String bodyStr = readBodyString(response);
                    if (!response.isSuccessful()) {
                        dispatchFailure(callbackExecutor, callback,
                                "HTTP " + response.code() + ": " + extractMessage(bodyStr));
                        return;
                    }
                    boolean inserted = true;
                    long serverId = 0;
                    try {
                        JsonObject json = GSON.fromJson(bodyStr, JsonObject.class);
                        if (json != null) {
                            if (json.has("inserted")) {
                                inserted = json.get("inserted").getAsBoolean();
                            }
                            if (json.has("record") && json.get("record").isJsonObject()) {
                                JsonObject rec = json.getAsJsonObject("record");
                                if (rec.has("id")) {
                                    serverId = rec.get("id").getAsLong();
                                }
                            }
                        }
                    } catch (JsonSyntaxException ignored) {
                        // 服务端返回简单 {"code":200} 时按成功处理。
                    }
                    UploadResult result = new UploadResult(inserted, serverId);
                    callbackExecutor.execute(() -> callback.onSuccess(result));
                } catch (IOException e) {
                    onFailure(c, e);
                }
            }
        });
        return call;
    }

    /** POST /api/ranks/sync 自动按默认 100 条/批顺序分片上传本地成绩（服务端按 roundId 幂等去重）。 */
    public static SyncTask syncBatch(String baseUrl, List<CloudRankItem> items,
                                     Executor callbackExecutor,
                                     ResultCallback<SyncResult> callback) {
        return syncBatch(baseUrl, items, SYNC_CHUNK_SIZE, callbackExecutor, callback);
    }

    /** 按指定分片大小顺序批量同步本地成绩，支持超过 200 条成绩稳定同步并累加最终结果。 */
    public static SyncTask syncBatch(String baseUrl, List<CloudRankItem> items, int chunkSize,
                                     Executor callbackExecutor,
                                     ResultCallback<SyncResult> callback) {
        SyncTask task = new SyncTask();
        if (items == null || items.isEmpty()) {
            task.dispatch(callbackExecutor, () -> callback.onSuccess(new SyncResult(0, 0)));
            return task;
        }
        int safeChunkSize = Math.max(1, Math.min(chunkSize, SYNC_CHUNK_SIZE));
        List<CloudRankItem> snapshot = new ArrayList<>(items);
        String url = trimTrailingSlash(baseUrl) + "/api/ranks/sync";
        sendSyncChunk(task, url, snapshot, 0, safeChunkSize, 0, 0, callbackExecutor, callback);
        return task;
    }

    private static void sendSyncChunk(SyncTask task, String url, List<CloudRankItem> allItems,
                                      int offset, int chunkSize,
                                      int accSynced, int accSkipped,
                                      Executor callbackExecutor,
                                      ResultCallback<SyncResult> callback) {
        if (task.isCancelled()) {
            return;
        }
        int end = Math.min(offset + chunkSize, allItems.size());
        List<CloudRankItem> chunk = allItems.subList(offset, end);
        RequestBody body = RequestBody.create(GSON.toJson(chunk), JSON);
        Request request = new Request.Builder()
                .url(url)
                .post(body)
                .build();
        Call call = CLIENT.newCall(request);
        task.setCurrentCall(call);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                if (!task.isCancelled()) {
                    task.dispatch(callbackExecutor, () -> callback.onFailure(formatNetworkError(e)));
                }
            }

            @Override
            public void onResponse(Call c, Response rawResponse) {
                try (Response response = rawResponse) {
                    if (task.isCancelled()) {
                        return;
                    }
                    String bodyStr = readBodyString(response);
                    if (!response.isSuccessful()) {
                        String error = "HTTP " + response.code() + ": " + extractMessage(bodyStr);
                        task.dispatch(callbackExecutor, () -> callback.onFailure(error));
                        return;
                    }
                    JsonObject json = GSON.fromJson(bodyStr, JsonObject.class);
                    int synced = json != null && json.has("synced") ? json.get("synced").getAsInt() : 0;
                    int skipped = json != null && json.has("skipped") ? json.get("skipped").getAsInt() : 0;
                    int nextSynced = accSynced + synced;
                    int nextSkipped = accSkipped + skipped;
                    if (end < allItems.size()) {
                        sendSyncChunk(task, url, allItems, end, chunkSize,
                                nextSynced, nextSkipped, callbackExecutor, callback);
                    } else {
                        SyncResult total = new SyncResult(nextSynced, nextSkipped);
                        task.dispatch(callbackExecutor, () -> callback.onSuccess(total));
                    }
                } catch (IOException e) {
                    onFailure(c, e);
                } catch (JsonSyntaxException e) {
                    task.dispatch(callbackExecutor, () -> callback.onFailure("同步响应解析失败"));
                }
            }
        });
    }

    /** GET /api/health 测试云端服务端连通性。 */
    public static Call checkHealth(String baseUrl, Executor callbackExecutor,
                                   ResultCallback<String> callback) {
        String url = trimTrailingSlash(baseUrl) + "/api/health";
        Request request = new Request.Builder()
                .url(url)
                .get()
                .build();
        Call call = CLIENT.newCall(request);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                dispatchFailure(callbackExecutor, callback, formatNetworkError(e));
            }

            @Override
            public void onResponse(Call c, Response rawResponse) {
                try (Response response = rawResponse) {
                    String bodyStr = readBodyString(response);
                    if (!response.isSuccessful()) {
                        dispatchFailure(callbackExecutor, callback,
                                "HTTP " + response.code() + ": " + extractMessage(bodyStr));
                        return;
                    }
                    callbackExecutor.execute(() -> callback.onSuccess("服务端连接正常"));
                } catch (IOException e) {
                    onFailure(c, e);
                }
            }
        });
        return call;
    }

    private static String readBodyString(Response response) throws IOException {
        ResponseBody body = response.body();
        return body == null ? "" : body.string();
    }

    private static String extractMessage(String bodyStr) {
        if (bodyStr == null || bodyStr.isBlank()) {
            return "服务响应异常";
        }
        try {
            JsonObject json = GSON.fromJson(bodyStr, JsonObject.class);
            if (json != null && json.has("message")) {
                return json.get("message").getAsString();
            }
        } catch (JsonSyntaxException ignored) {
            // 非 JSON 错误体直接返回原文摘要。
        }
        return bodyStr.length() > 80 ? bodyStr.substring(0, 80) : bodyStr;
    }

    private static String formatNetworkError(IOException e) {
        String msg = e.getMessage();
        return (msg == null || msg.isBlank()) ? "无法连接到云端服务器" : msg;
    }

    private static void dispatchFailure(Executor executor, ResultCallback<?> callback, String error) {
        executor.execute(() -> callback.onFailure(error));
    }

    private static String trimTrailingSlash(String baseUrl) {
        if (baseUrl.endsWith("/")) {
            return baseUrl.substring(0, baseUrl.length() - 1);
        }
        return baseUrl;
    }
}
