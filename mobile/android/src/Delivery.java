package cn.yaojin.camera;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import org.json.*;

/** One bounded turn for one recording. The PC's offset is authoritative after a disconnect. */
final class Delivery {
    static final int SMALL = 64 * 1024, LARGE = 2 * 1024 * 1024;
    static final long LIMIT = 8L * 1024 * 1024 * 1024;
    private static final Set<String> TERMINAL = new HashSet<>(Arrays.asList("done","blocked","error","partial"));
    private static final Set<String> PROCESSING = new HashSet<>(Arrays.asList("queued","publishing","checking"));

    interface Remote {
        JSONObject call(String method, String path, byte[] body, int size, long total, long offset) throws Exception;
    }
    interface Progress {
        void save(String message, boolean finished) throws JSONException;
    }
    static void check() throws InterruptedException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }
    static String digest(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(file)) {
            byte[] data = new byte[262144];
            int n;
            while ((n = in.read(data)) > 0) {
                check();
                digest.update(data, 0, n);
            }
        }
        return Link.hex(digest.digest());
    }

    static void advance(File file, JSONObject job, Remote remote, Progress progress) throws Exception {
        long length = file.length();
        String sha = job.optString("sha");
        boolean received = job.optBoolean("received");
        if (!received && (length == 0 || length > LIMIT)) {
            progress.save(length == 0 ? "未找到本地原片" : "文件超过 8 GB", true);
            return;
        }
        if (sha.isEmpty()) {
            progress.save("正在核对原片", false);
            sha = digest(file);
            job.put("sha", sha).put("total", length);
            progress.save("正在连接电脑", false);
        }
        if (!sha.matches("[0-9a-f]{64}")) throw new IOException("原片编号异常");
        String path = "/jobs/" + sha;
        check();
        JSONObject response = remote.call("GET", path, null, 0, 0, 0);
        byte[] buffer = null;
        for (int turn = 0; ; turn++) {
            check();
            String state = response.getString("state");
            long offset = response.getLong("offset");
            if (received && state.equals("new")) {
                progress.save("电脑找不到原任务，请先核对麦田，未重新发送", true);
                return;
            }
            if (TERMINAL.contains(state) || PROCESSING.contains(state)) {
                if (length > 0 && offset != length) throw new IOException("电脑回执长度异常");
                // First confirmation only. Include local queue/retry time, never publishing time.
                long start=job.optLong("submittedAt"), now=System.currentTimeMillis();
                if(!received && start>0 && now>=start && !job.has("arrivalMs"))
                    job.put("arrivalMs",now-start);
                job.remove("chunk");
                job.put("received", true).put("state", state).put("offset", offset)
                   .put("results", response.optJSONArray("results"));
                progress.save(Receipts.display(job,response.optString("message","电脑已收齐")), TERMINAL.contains(state));
                return;
            }
            if (!"new".equals(state) && !"uploading".equals(state)) throw new IOException("电脑回执状态异常");
            if (length == 0 || length > LIMIT) {
                progress.save("电脑要求重传，请先核对手机原片", true);
                return;
            }
            if (offset < 0 || offset > length) throw new IOException("电脑进度异常");
            if (offset == 0) job.remove("chunk");
            job.put("state","uploading").put("received",false).put("offset",offset).put("total",length);
            if (offset == length) {
                progress.save("传输完成，等待电脑确认收齐", false);
                return;
            }
            progress.save("上传中  " + (offset * 100 / length) + "%", false);
            if (turn >= 8) return; // let other uploads and receipts make progress
            if (buffer == null) buffer = new byte[LARGE];
            int chunk = Math.max(SMALL, Math.min(LARGE, job.optInt("chunk", SMALL)));
            int size = (int)Math.min(length-offset, chunk);
            try (RandomAccessFile in = new RandomAccessFile(file,"r")) {
                in.seek(offset);
                in.readFully(buffer,0,size);
            }
            long start = System.nanoTime();
            job.remove("chunk");
            response = remote.call("PUT", path, buffer, size, length, offset);
            if (response.getLong("offset") <= offset) throw new IOException("分片未确认");
            long millis = (System.nanoTime()-start) / 1000000L;
            job.put("chunk", millis < 1500 ? chunk*2 : millis > 5000 ? chunk/2 : chunk);
        }
    }
}
