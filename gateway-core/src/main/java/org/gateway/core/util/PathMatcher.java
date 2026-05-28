package org.gateway.core.util;

/**
 * 路径模式匹配工具类
 * 支持 * 单段通配和 ** 多段通配，供路由匹配和认证路径匹配复用
 */
public class PathMatcher {

    /**
     * 判断路径是否匹配模式
     *
     * @param pattern 模式，如 /api/user/**
     * @param path    路径，如 /api/user/123
     * @return 是否匹配
     */
    public static boolean match(String pattern, String path) {
        if (pattern == null || path == null) {
            return false;
        }
        if (pattern.isEmpty() || path.isEmpty()) {
            return pattern.equals(path);
        }
        return matchSegments(normalize(pattern), normalize(path));
    }

    /**
     * 归一化：按 / 分割，不 strip 前导 /。
     * "/" 特殊处理为 ["/"]，保证至少有 1 段可参与匹配。
     * "/api/user" -> ["", "api", "user"]
     */
    private static String[] normalize(String p) {
        return p.split("/");
    }

    /**
     * 贪心双指针匹配，与原 CompiledRoute 算法一致。
     * 遇到 ** 后匹配失败时，回退 pattern 指针让 ** 多吃一段。
     */
    private static boolean matchSegments(String[] pattern, String[] path) {
        int pi = 0;
        int si = 0;
        int starSi = -1;

        while (pi < path.length) {
            String seg = si < pattern.length ? pattern[si] : null;

            if (seg != null && ("*".equals(seg) || seg.equals(path[pi]))) {
                si++;
                pi++;
            } else if (seg != null && "**".equals(seg)) {
                starSi = si++;
            } else if (starSi != -1) {
                si = starSi + 1;
                pi++;
            } else {
                return false;
            }
        }

        while (si < pattern.length && "**".equals(pattern[si])) si++;
        return si == pattern.length;
    }
}
