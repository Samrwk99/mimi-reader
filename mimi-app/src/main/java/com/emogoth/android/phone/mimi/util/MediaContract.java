package com.emogoth.android.phone.mimi.util;

import com.emogoth.android.phone.mimi.site.BoardName;
import com.emogoth.android.phone.mimi.site.engine.SiteFile;
import com.emogoth.android.phone.mimi.site.engine.SiteFiles;
import com.mimireader.chanlib.models.ChanPost;
import com.mimireader.chanlib.models.ArchivedChanPost;
import java.util.List;
import okhttp3.HttpUrl;
import org.jsoup.parser.Parser;

import java.util.Locale;

/** Validates and normalizes the fields required to build remote media URLs. */
public final class MediaContract {
    private MediaContract() {
    }

    public static boolean hasRemoteMedia(ChanPost post) {
        return post != null
                && post.getNo() > 0L
                && !isBlank(post.getTim())
                && !normalizedExtension(post.getExt()).isEmpty();
    }

    public static String normalizedExtension(String extension) {
        if (isBlank(extension)) {
            return "";
        }

        String normalized = extension.trim().toLowerCase(Locale.ROOT);
        if (!normalized.startsWith(".")) {
            normalized = "." + normalized;
        }
        return normalized.length() > 1 ? normalized : "";
    }

    public static String originalFilename(ChanPost post) {
        if (post == null) {
            return "media";
        }
        return isBlank(post.getFilename()) ? post.getTim() : post.getFilename().trim();
    }

    public static boolean isFlash(ChanPost post) {
        return post != null && ".swf".equals(normalizedExtension(post.getExt()));
    }

    /** /f/ stores SWF files under their original name, unlike other board attachments. */
    public static String mediaUrl(String baseUrl, String board, ChanPost post) {
        if (post instanceof ArchivedChanPost) {
            String link = ((ArchivedChanPost) post).mediaLink;
            if (!isBlank(link)) return link;
        }
        List<SiteFile> files = SiteFiles.of(post);
        if (!files.isEmpty()) return files.get(0).getUrl();
        String name = "f".equals(board) && isFlash(post)
                ? Parser.unescapeEntities(originalFilename(post), false)
                : post.getTim();
        return HttpUrl.get(baseUrl).newBuilder()
                .addPathSegment(board)
                .addPathSegment(name + normalizedExtension(post.getExt()))
                .build().toString();
    }

    /**
     * The name a downloaded file is cached under. Names are only unique within one site, so files
     * from added sites also carry the site and their address.
     */
    public static String cacheName(String board, String url, String fileName) {
        String site = BoardName.siteId(board);
        return site == null ? fileName : site + "_" + Integer.toHexString(url.hashCode()) + "_" + fileName;
    }

    /**
     * How large a file must be to count as complete, or 0 when that isn't known. Other sites round
     * the size or give the one from before they cleaned the file up.
     */
    public static long expectedSize(String board, long size) {
        return BoardName.siteId(board) == null ? size : 0L;
    }

    /** An empty URL means the board supplies no thumbnail; callers show a local media icon. */
    public static String thumbnailUrl(String baseUrl, String board, ChanPost post) {
        if (post instanceof ArchivedChanPost) {
            String link = ((ArchivedChanPost) post).thumbLink;
            if (!isBlank(link)) return link;
        }
        List<SiteFile> files = SiteFiles.of(post);
        if (!files.isEmpty()) return files.get(0).getThumb();
        if ("f".equals(board) && isFlash(post)) return "";
        return HttpUrl.get(baseUrl).newBuilder()
                .addPathSegment(board)
                .addPathSegment(post.getTim() + "s.jpg")
                .build().toString();
    }

    private static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
