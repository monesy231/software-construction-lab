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
 * 用 OkHttp 的 enqueue() 异步上传成绩和查询榜单，响应由 Gson 解析。
 * 页面传入 getMainExecutor()，让回调在主线程更新列表和提示信息。
 */
public final class CloudRankClient {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Type RANK_LIST_TYPE = new TypeToken<List<CloudRankItem>>() { }.getType();
    private static final int DEFAULT_LIMIT = 50;
    // 默认每批上传 100 条，服务端另有限制，每批最多 200 条、请求体最多 128 KiB。
    public static final int SYNC_CHUNK_SIZE = 100;

    // 查询、上传和连通性测试共用连接池和调度线程。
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

    /** 重复上传同一局也可能收到 HTTP 200，通过 inserted 判断本次是否新增记录。 */
    public record UploadResult(boolean inserted, long serverId) {
    }

    /** 累计各批结果，synced 统计新增记录，skipped 包含重复局号和空记录。 */
    public record SyncResult(int synced, int skipped) {
    }

    /** 三个接口都返回业务状态码，单条上传和批量同步另带各自的结果。 */
    private static final class RankReply {
        int code;
        String message;
        String status;
        Boolean inserted;
        CloudRankItem record;
        Integer synced;
        Integer skipped;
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
                    List<CloudRankItem> items = GSON.fromJson(readSuccessBody(response), RANK_LIST_TYPE);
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
                    RankReply reply = readRankReply(response);
                    // 讲义的简短应答只有 code，本项目另用 inserted=false 标识重复上传。
                    UploadResult result = new UploadResult(!Boolean.FALSE.equals(reply.inserted),
                            reply.record == null ? 0 : reply.record.id);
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

    /** 收到本批成功响应后再发送下一批，失败时停止，重试时由服务端按局号去重。 */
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
                    RankReply reply = readRankReply(response);
                    // 新增和跳过的条数之和应等于本批提交数，确认完整后再发下一批。
                    if (reply.synced == null || reply.skipped == null || reply.synced < 0
                            || reply.skipped < 0 || reply.synced + reply.skipped != chunk.size()) {
                        throw new IOException("服务端未确认本批成绩的同步结果");
                    }
                    int nextSynced = accSynced + reply.synced;
                    int nextSkipped = accSkipped + reply.skipped;
                    if (end < allItems.size()) {
                        sendSyncChunk(task, url, allItems, end, chunkSize,
                                nextSynced, nextSkipped, callbackExecutor, callback);
                    } else {
                        SyncResult total = new SyncResult(nextSynced, nextSkipped);
                        task.dispatch(callbackExecutor, () -> callback.onSuccess(total));
                    }
                } catch (IOException e) {
                    onFailure(c, e);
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
                    RankReply reply = readRankReply(response);
                    if (!"ok".equalsIgnoreCase(reply.status)) {
                        throw new IOException("云榜服务未就绪，请检查服务器地址和端口");
                    }
                    callbackExecutor.execute(() -> callback.onSuccess("服务端连接正常"));
                } catch (IOException e) {
                    onFailure(c, e);
                }
            }
        });
        return call;
    }

    private static String readSuccessBody(Response response) throws IOException {
        ResponseBody body = response.body();
        String text = body == null ? "" : body.string();
        if (!response.isSuccessful()) {
            throw new IOException("HTTP " + response.code() + ": " + extractMessage(text));
        }
        return text;
    }

    /** 连错端口时普通网页也可能返回 HTTP 200，还需确认云榜的 JSON 业务状态。 */
    private static RankReply readRankReply(Response response) throws IOException {
        RankReply reply;
        try {
            reply = GSON.fromJson(readSuccessBody(response), RankReply.class);
        } catch (JsonSyntaxException e) {
            throw new IOException("云榜响应格式异常，请检查服务器地址和端口", e);
        }
        if (reply == null || reply.code != 200) {
            String message = reply == null ? null : reply.message;
            throw new IOException(message == null || message.isBlank() ? "云榜服务未确认请求成功" : message);
        }
        return reply;
    }

    private static String extractMessage(String bodyStr) {
        if (bodyStr == null || bodyStr.isBlank()) {
            return "服务响应异常";
        }
        try {
            JsonObject json = GSON.fromJson(bodyStr, JsonObject.class);
            if (json != null && json.has("message") && json.get("message").isJsonPrimitive()) {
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
