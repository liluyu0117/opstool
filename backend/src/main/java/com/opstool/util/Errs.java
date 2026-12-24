package com.opstool.util;

public final class Errs {

    private Errs() {
    }

    /** Root-cause message for friendly API errors. */
    public static String message(Throwable e) {
        if (e == null) {
            return "未知错误";
        }
        Throwable t = e;
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        String m = t.getMessage();
        return m == null || m.isBlank() ? t.getClass().getSimpleName() : m;
    }

    /**
     * Friendly Chinese hint for common network / connection failures, or null when the error is not network related.
     */
    public static String networkHint(Throwable e) {
        if (e == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        int depth = 0;
        while (t != null && depth++ < 12) {
            sb.append(t.getClass().getName()).append(' ').append(t.getMessage()).append(' ');
            if (t.getCause() == t) {
                break;
            }
            t = t.getCause();
        }
        String s = sb.toString().toLowerCase();
        if (containsAny(s, "can not read response", "unexpectedly lost", "read 0 bytes", "connection was unexpectedly", "end of stream")) {
            return "与数据库服务器的连接被意外中断，可能是网络波动或服务端超时断开，请检查网络后重试";
        }
        if (containsAny(s, "communications link failure", "communicationsexception", "last packet successfully received", "packet sent")) {
            return "与数据库服务器的通信已断开，请检查网络后重试";
        }
        if (containsAny(s, "server has gone away", "lost connection", "connection is closed", "no operations allowed after connection closed")) {
            return "数据库连接已断开，请检查网络后重试";
        }
        if (containsAny(s, "connection reset", "broken pipe", "socket closed", "socketexception", "eofexception")) {
            return "网络连接被重置，请检查网络后重试";
        }
        if (containsAny(s, "timed out", "timeout", "timeoutexception")) {
            return "连接数据库超时，可能是网络较慢或服务器繁忙，请稍后重试";
        }
        if (containsAny(s, "connection refused", "connectexception")) {
            return "数据库拒绝连接，请确认数据库服务已启动且地址、端口正确";
        }
        if (containsAny(s, "unknownhost", "no route to host", "network is unreachable", "nodename nor servname")) {
            return "无法找到数据库服务器，请检查服务器地址和网络";
        }
        if (containsAny(s, "access denied")) {
            return "数据库账号或密码错误，或该账号无权访问该对象";
        }
        if (containsAny(s, "too many connections")) {
            return "数据库连接数已满，请稍后重试";
        }
        if (containsAny(s, "out of memory", "outofmemory")) {
            return "服务器或数据库内存不足，请稍后重试";
        }
        return null;
    }

    private static boolean containsAny(String s, String... keys) {
        for (String k : keys) {
            if (s.contains(k)) {
                return true;
            }
        }
        return false;
    }
}
