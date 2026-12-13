package com.curio.tv;

import java.util.HashSet;
import java.util.Set;

/**
 * 极简广告拦截：按域名黑名单在 shouldInterceptRequest 里直接返回 403。
 *
 * 规则刻意做得「保守但有效」：只拦常见的广告/统计/弹窗域名，
 * 不碰 CDN 主域，避免把页面主资源拦成白屏。
 */
final class AdBlock {

    private AdBlock() {}

    private static final Set<String> HOSTS = new HashSet<>();
    private static final Set<String> SUFFIX = new HashSet<>();

    static {
        // 广告
        String[] h = {
                "doubleclick.net", "googleadservices.com", "googlesyndication.com",
                "adservice.google.com", "adnxs.com", "adsrvr.org", "adcolony.com",
                "applovin.com", "unityads.unity3d.com", "criteo.com", "criteo.net",
                "taboola.com", "outbrain.com", "zedo.com", "serving-sys.com",
                "moatads.com", "rubiconproject.com", "pubmatic.com", "openx.net",
                "smartadserver.com", "adform.net", "casalemedia.com", "sharethrough.com",
                "mgid.com", "propellerads.com", "popads.net", "popcash.net",
                "adsterra.com", "exoclick.com", "juicyads.com", "trafficjunky.com",
                "dsp.biddingx.com", "cpro.baidu.com", "pos.baidu.com", "cbjs.baidu.com",
                "dup.baidustatic.com", "union.baidu.com", "tanx.com", "alimama.com",
                "gdt.qq.com", "e.qq.com", "pgdt.gtimg.cn", "adsmind.gdtimg.com",
                // 统计 / 埋点
                "google-analytics.com", "googletagmanager.com", "googletagservices.com",
                "scorecardresearch.com", "quantserve.com", "hotjar.com", "mouseflow.com",
                "fullstory.com", "mixpanel.com", "segment.io", "amplitude.com",
                "hm.baidu.com", "cnzz.com", "umeng.com", "mc.yandex.ru",
                "stat.ameba.jp", "clarity.ms", "bat.bing.com",
                // 弹窗 / 推广
                "onclickads.net", "popmyads.com", "adf.ly", "shorte.st",
                "linkbucks.com", "ouo.io", "fc2ad.com"
        };
        for (String s : h) HOSTS.add(s);

        // 整段后缀（子域全拦）
        String[] s = {
                ".doubleclick.net", ".googlesyndication.com", ".googleadservices.com",
                ".adnxs.com", ".taboola.com", ".outbrain.com", ".criteo.com",
                ".moatads.com", ".rubiconproject.com", ".pubmatic.com",
                ".popads.net", ".propellerads.com", ".adsterra.com",
                ".cnzz.com", ".umeng.com", ".hm.baidu.com"
        };
        for (String x : s) SUFFIX.add(x);
    }

    static boolean blocked(String url) {
        if (url == null || url.isEmpty()) return false;
        String host = hostOf(url);
        if (host == null || host.isEmpty()) return false;
        host = host.toLowerCase();
        if (HOSTS.contains(host)) return true;
        for (String suf : SUFFIX) {
            if (host.endsWith(suf)) return true;
        }
        // 常见的 /ads/ /adserver/ /banner 路径（只在广告域上命中，避免误伤）
        return false;
    }

    private static String hostOf(String url) {
        try {
            int i = url.indexOf("://");
            String rest = i >= 0 ? url.substring(i + 3) : url;
            int slash = rest.indexOf('/');
            if (slash >= 0) rest = rest.substring(0, slash);
            int at = rest.indexOf('@');
            if (at >= 0) rest = rest.substring(at + 1);
            int colon = rest.indexOf(':');
            if (colon >= 0) rest = rest.substring(0, colon);
            return rest;
        } catch (Exception e) {
            return null;
        }
    }
}
