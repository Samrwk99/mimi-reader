package com.emogoth.android.phone.mimi.service;

import com.mimireader.chanlib.models.ChanPost;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class BatchDownloadWorkerTest {
    @Rule
    public final TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test
    public void bothDownloadsSucceedWhenRacingToCreateTheCacheDirectory() throws Exception {
        final String path = new File(temporaryFolder.getRoot(), "batch_downloads/job").getPath();
        // Holds each thread inside mkdirs() until both have seen that the directory is missing.
        final CyclicBarrier bothSawItMissing = new CyclicBarrier(2);
        final ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            final Future<Boolean> first = executor.submit(() ->
                    BatchDownloadWorker.ensureDirectory(new RacingDirectory(path, bothSawItMissing)));
            final Future<Boolean> second = executor.submit(() ->
                    BatchDownloadWorker.ensureDirectory(new RacingDirectory(path, bothSawItMissing)));

            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertTrue(second.get(10, TimeUnit.SECONDS));
            assertTrue(new File(path).isDirectory());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void reportsFailureWhenTheCacheDirectoryCannotBeCreated() throws Exception {
        final File blockingFile = temporaryFolder.newFile("batch_downloads");
        assertFalse(BatchDownloadWorker.ensureDirectory(new File(blockingFile, "job")));
    }

    @Test
    public void cleanupWaitsForDownloadsThatAreStillStopping() throws Exception {
        final File cacheDir = new File(temporaryFolder.getRoot(), "batch_downloads/job");
        final ExecutorService executor = startDownloadThatStopsSlowly(cacheDir);

        assertTrue(BatchDownloadWorker.stopDownloads(executor, 10_000L));

        assertTrue(executor.isTerminated());
        assertFalse(cacheDir.exists());
    }

    @Test
    public void cleanupStillWaitsWhenTheWorkerThreadIsInterrupted() throws Exception {
        final File cacheDir = new File(temporaryFolder.getRoot(), "batch_downloads/job");
        final ExecutorService executor = startDownloadThatStopsSlowly(cacheDir);

        final boolean terminated;
        final boolean interruptRestored;
        Thread.currentThread().interrupt();
        try {
            terminated = BatchDownloadWorker.stopDownloads(executor, 10_000L);
        } finally {
            // Also clears the flag so it cannot leak into other tests.
            interruptRestored = Thread.interrupted();
        }

        assertTrue(terminated);
        assertTrue(interruptRestored);
        assertFalse(cacheDir.exists());
    }

    @Test
    public void cleanupStillRunsAfterTheWorkersWaitExpires() throws Exception {
        final File cacheDir = temporaryFolder.newFolder("batch");
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final ExecutorService executor = BatchDownloadWorker.newBatchExecutor(cacheDir, 1);
        try {
            Future<Boolean> lateWrite = executor.submit(() -> {
                started.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        return false;
                    }
                } catch (InterruptedException stopped) {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        return false;
                    }
                }
                return BatchDownloadWorker.ensureDirectory(cacheDir)
                        && new File(cacheDir, "late.part").createNewFile();
            });
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertFalse(BatchDownloadWorker.stopDownloads(executor, 0L));
            assertTrue(cacheDir.isDirectory());
            release.countDown();
            assertTrue(lateWrite.get(10, TimeUnit.SECONDS));
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
            assertFalse(cacheDir.exists());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    /** Starts a task that, once cancelled, still writes one last file before it ends. */
    private static ExecutorService startDownloadThatStopsSlowly(File cacheDir) throws Exception {
        final CountDownLatch started = new CountDownLatch(1);
        final ExecutorService executor = BatchDownloadWorker.newBatchExecutor(cacheDir, 1);
        executor.submit(() -> {
            started.countDown();
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException cancelled) {
                Thread.sleep(200L);
            }
            return BatchDownloadWorker.ensureDirectory(cacheDir)
                    && new File(cacheDir, "late.part").createNewFile();
        });
        assertTrue(started.await(10, TimeUnit.SECONDS));
        return executor;
    }

    @Test
    public void retriesTransientHttpFailures() {
        assertTrue(BatchDownloadWorker.isRetryableHttpStatus(408));
        assertTrue(BatchDownloadWorker.isRetryableHttpStatus(429));
        assertTrue(BatchDownloadWorker.isRetryableHttpStatus(500));
        assertTrue(BatchDownloadWorker.isRetryableHttpStatus(503));
    }

    @Test
    public void doesNotRetryPermanentHttpFailures() {
        assertFalse(BatchDownloadWorker.isRetryableHttpStatus(400));
        assertFalse(BatchDownloadWorker.isRetryableHttpStatus(403));
        assertFalse(BatchDownloadWorker.isRetryableHttpStatus(404));
    }

    @Test
    public void acceptsOnlyExistingFilesWithTheExpectedSize() {
        assertTrue(BatchDownloadWorker.isCompleteFile(6_210_678L, 6_210_678L));
        assertFalse(BatchDownloadWorker.isCompleteFile(5_010_799L, 6_210_678L));
        assertFalse(BatchDownloadWorker.isCompleteFile(0L, 0L));
        assertTrue(BatchDownloadWorker.isCompleteFile(1L, 0L));
    }

    @Test
    public void rejectsConflictingExpectedAndHttpLengths() {
        assertTrue(BatchDownloadWorker.areLengthsCompatible(6_210_678L, 6_210_678L));
        assertTrue(BatchDownloadWorker.areLengthsCompatible(6_210_678L, -1L));
        assertTrue(BatchDownloadWorker.areLengthsCompatible(0L, 6_210_678L));
        assertFalse(BatchDownloadWorker.areLengthsCompatible(6_210_678L, 5_010_799L));
    }

    @Test
    public void acceptsOnlyCompleteTransfers() {
        assertTrue(BatchDownloadWorker.isCompleteTransfer(
                6_210_678L, 6_210_678L, 6_210_678L));
        assertTrue(BatchDownloadWorker.isCompleteTransfer(
                6_210_678L, 6_210_678L, -1L));
        assertFalse(BatchDownloadWorker.isCompleteTransfer(
                5_010_799L, 6_210_678L, 6_210_678L));
        assertFalse(BatchDownloadWorker.isCompleteTransfer(0L, 0L, -1L));
    }

    @Test
    public void sanitizesMissingEmptyAndNestedFilenames() {
        assertEquals("download", BatchDownloadWorker.sanitizeFilename(null));
        assertEquals("download", BatchDownloadWorker.sanitizeFilename("   "));
        assertEquals("photo.mp4", BatchDownloadWorker.sanitizeFilename("../photo.mp4"));
        assertEquals("video.webm", BatchDownloadWorker.sanitizeFilename("my/video.webm"));
        assertEquals("video.webm", BatchDownloadWorker.sanitizeFilename("my\\video.webm"));
    }

    @Test
    public void createsTemporaryNamesThatRetainTheMediaExtension() {
        assertEquals("photo.jpg.mimi-part.jpg",
                BatchDownloadWorker.temporaryFilename("photo.jpg", "jpg"));
        assertEquals("download.mimi-part",
                BatchDownloadWorker.temporaryFilename("download", ""));
        assertEquals("download.mimi-part",
                BatchDownloadWorker.temporaryFilename("download", null));
    }

    @Test
    public void differentImagesWithTheSameNameAreKeptApart() {
        final List<ChanPost> posts = Arrays.asList(
                image("111", 10, "a"), image("222", 20, "b"), image("333", 30, "c"));

        assertEquals(Arrays.asList("image.jpg", "image-222.jpg", "IMAGE-333.jpg"),
                namesFor(posts, Collections.emptyMap(), "image.jpg", "image.jpg", "IMAGE.jpg"));
    }

    @Test
    public void imageAlreadyInTheFolderIsNotReplacedByADifferentOne() {
        assertEquals(Collections.singletonList("image-222.jpg"),
                namesFor(Collections.singletonList(image("222", 20, "b")),
                        Collections.singletonMap("image.jpg", 10L), "image.jpg"));
    }

    @Test
    public void savingTheSameImagesAgainGivesTheSameNames() {
        final List<ChanPost> posts = Arrays.asList(image("111", 10, "a"), image("222", 20, "b"));
        final List<String> first = namesFor(posts, Collections.emptyMap(), "image.jpg", "image.jpg");

        final Map<String, Long> folder = new HashMap<>();
        folder.put(first.get(0), 10L);
        folder.put(first.get(1), 20L);

        assertEquals(first, namesFor(posts, folder, "image.jpg", "image.jpg"));
    }

    @Test
    public void namesThatDoNotClashAreLeftAlone() {
        final List<ChanPost> posts = Arrays.asList(
                image("111", 10, "a"), image("222", 20, "b"), image("333", 10, "a"));

        // The last one is a repost of the first, so one copy is enough.
        assertEquals(Arrays.asList("image.jpg", "photo", "image.jpg"),
                namesFor(posts, Collections.emptyMap(), "image.jpg", "photo", "image.jpg"));
    }

    @Test
    public void addedSitesDoNotRenameSavedFilesBecauseTheirSizesAreRounded() {
        assertEquals(Collections.singletonList("image-222.jpg"),
                namesFor("b@8kun.top", Collections.singletonList(image("222", 20, "b")),
                        Collections.singletonMap("image-222.jpg", 23L), "image-222.jpg"));
    }

    private static ChanPost image(String tim, int size, String md5) {
        final ChanPost post = new ChanPost();
        post.setTim(tim);
        post.setFsize(size);
        post.setMd5(md5);
        return post;
    }

    private static List<String> namesFor(List<ChanPost> posts, Map<String, Long> folder, String... names) {
        return namesFor("g", posts, folder, names);
    }

    private static List<String> namesFor(String board, List<ChanPost> posts, Map<String, Long> folder,
                                         String... names) {
        final List<String> filenames = new ArrayList<>(Arrays.asList(names));
        BatchDownloadWorker.separateSameNames(board, posts, filenames,
                name -> folder.getOrDefault(name, BatchDownloadWorker.NO_FILE));
        return filenames;
    }

    private static final class RacingDirectory extends File {
        private final CyclicBarrier barrier;

        RacingDirectory(String path, CyclicBarrier barrier) {
            super(path);
            this.barrier = barrier;
        }

        @Override
        public boolean mkdirs() {
            try {
                barrier.await(5, TimeUnit.SECONDS);
            } catch (Exception error) {
                throw new AssertionError(error);
            }
            return super.mkdirs();
        }
    }
}
