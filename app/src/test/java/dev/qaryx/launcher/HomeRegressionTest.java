package dev.qaryx.launcher;

import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

import static org.junit.Assert.assertTrue;

public final class HomeRegressionTest {
    @Test public void frameHasOneTerminalOutcome() {
        for (DockFrame.Outcome first : DockFrame.Outcome.values()) {
            DockFrame old = new DockFrame();
            assertTrue(old.finish(first));
            DockFrame current = new DockFrame();
            assertTrue(!old.finish(DockFrame.Outcome.PRESENTED));
            assertTrue(current.finish(DockFrame.Outcome.PRESENTED));
        }
    }

    @Test public void refreshDuringRepeatSchedulesAnotherRead() {
        RefreshGate gate = new RefreshGate();
        for (int pass = 0; pass < 3; pass++) {
            assertTrue(gate.request());
            for (int i = 0; i < 10; i++) assertTrue(!gate.request());
            assertTrue(gate.finish());
        }
        assertTrue(gate.request());
        assertTrue(!gate.finish());
    }

    @Test public void watchNextKeepsStableTopTwelvePerPackage() {
        List<Integer> a = new ArrayList<>(), b = new ArrayList<>();
        for (int id = 0; id < 80; id++) {
            StableTop.add(id % 2 == 0 ? a : b, 12, value -> value / 16, id);
        }
        assertTrue(a.size() == 12 && b.size() == 12);
        for (int i = 0; i < 12; i++) {
            int expected = i < 8 ? 64 + i * 2 : 48 + (i - 8) * 2;
            assertTrue(a.get(i) == expected && b.get(i) == expected + 1);
        }
    }

    @Test public void radioUsesDisplayedTarget() {
        for (boolean target : new boolean[]{true, false}) {
            assertTrue(RadioTarget.apply(target, () -> target, ignored -> {throw new AssertionError();}));
            assertTrue(RadioTarget.apply(target, () -> !target, requested -> requested == target));
        }
    }

    @Test public void unrelatedFragmentsDoNotClassifyPackages() {
        for (String fragment : new String[]{"restart", "lamp", "division", "player"}) {
            assertTrue(!PackageRoles.media("example." + fragment, fragment));
            assertTrue(!PackageRoles.utility("example." + fragment, fragment));
        }
        assertTrue(PackageRoles.media("com.google.android.youtube.tv", "YouTube для ТВ"));
    }

    @Test public void posterRetryIsBoundedAndCancellable() {
        PosterRequest poster = new PosterRequest();
        for (int i = 0; i < 3; i++) {
            long now = i * PosterRequest.RETRY_MS;
            assertTrue(poster.begin(now));
            assertTrue(!poster.begin(now));
            assertTrue(poster.finish(false, now) == (i < 2));
            assertTrue(!poster.begin(now + 1));
        }
        assertTrue(!poster.begin(Long.MAX_VALUE));
        PosterRequest retry = new PosterRequest();
        assertTrue(retry.begin(0) && retry.finish(false, 0));
        assertTrue(retry.begin(PosterRequest.RETRY_MS));
        assertTrue(!retry.finish(true, PosterRequest.RETRY_MS));
        assertTrue(!retry.begin(Long.MAX_VALUE));
        PosterRequest cancelled = new PosterRequest();
        assertTrue(cancelled.begin(0));
        cancelled.cancel();
        assertTrue(!cancelled.finish(false, 0) && !cancelled.begin(Long.MAX_VALUE));
    }
}
