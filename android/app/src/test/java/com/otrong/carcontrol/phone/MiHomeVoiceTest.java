package com.otrong.carcontrol.phone;

import org.junit.Test;

import java.util.EnumSet;

import static com.otrong.carcontrol.phone.MiHomeVoice.Command.FIND;
import static com.otrong.carcontrol.phone.MiHomeVoice.Command.LOCK;
import static com.otrong.carcontrol.phone.MiHomeVoice.Command.TEST;
import static com.otrong.carcontrol.phone.MiHomeVoice.Command.UNLOCK;
import static com.otrong.carcontrol.phone.MiHomeVoice.Command.WINDOW_OPEN;
import static com.otrong.carcontrol.phone.MiHomeVoice.Command.WINDOW_VENT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public final class MiHomeVoiceTest {
    @Test public void namespacesAreIsolatedAndUnverifiedLynkControlsAreClosed() {
        assertEquals(TEST, MiHomeVoice.match("LYNKCO_V1", "LYNKCO_V1:TEST", null, null).command());
        assertNull(MiHomeVoice.match("LYNKCO_V1", "GARAGE_V1:TEST", null, null));
        assertNull(MiHomeVoice.match("GARAGE_V1", "LYNKCO_V1:TEST", null, null));
        for (MiHomeVoice.Command command : MiHomeVoice.Command.values()) {
            if (!MiHomeVoice.enabled("LYNKCO_V1", command)) assertNull(MiHomeVoice.match("LYNKCO_V1", "LYNKCO_V1:" + command.name(), null, null));
        }
    }

    @Test public void lynkListsSupportedCommands() {
        assertEquals(9, MiHomeVoice.commands("LYNKCO_V1").length);
        for (MiHomeVoice.Command command : MiHomeVoice.commands("LYNKCO_V1")) {
            assertEquals(command, MiHomeVoice.match("LYNKCO_V1", "LYNKCO_V1:" + command.name(), null, null).command());
            assertNull(MiHomeVoice.action("LYNKCO_V1", command));
        }
        MiHomeVoice voice = new MiHomeVoice();
        for (String code : new String[]{"LYNKCO_V1:FIND", "LYNKCO_V1:ENGINE", "LYNKCO_V1:SUNROOF",
                "LYNKCO_V1:HEAT", "LYNKCO_V1:COOL"}) {
            VoiceAdapter.Proposal proposal = voice.parse(BrandConfig.LYNKCO,
                    new VoiceAdapter.Notice(MiHomeVoice.PACKAGE, code, 60_000, code, null, null));
            assertNotNull(proposal);
            assertEquals(VoiceAdapter.Kind.CONTROL, proposal.kind());
            assertNotNull(proposal.toggle());
        }
        for (MiHomeVoice.Command command : new MiHomeVoice.Command[]{LOCK, UNLOCK, WINDOW_OPEN, WINDOW_VENT, MiHomeVoice.Command.WINDOW_CLOSE}) {
            assertNull(MiHomeVoice.match("LYNKCO_V1", "LYNKCO_V1:" + command.name(), null, null));
        }
        assertNull(MiHomeVoice.match("UNKNOWN", "UNKNOWN:TEST", null, null));
        assertNull(MiHomeVoice.match("LYNKCO_V1", "LYNKCO_V1:LOCK", "LYNKCO_V1:TEST", null));
    }

    @Test public void acceptsOnlyTheOfficialPackage() {
        assertTrue(MiHomeVoice.isSource("com.xiaomi.smarthome"));
        assertFalse(MiHomeVoice.isSource("com.xiaomi.smarthome.other"));
        assertFalse(MiHomeVoice.isSource("米家"));
    }

    @Test public void recognizesExactCodesAndRejectsConflictingFields() {
        assertEquals(new MiHomeVoice.Match(TEST, "正文"),
                MiHomeVoice.match(new StringBuilder(TEST.code), TEST.code, "米家"));
        assertEquals(new MiHomeVoice.Match(FIND, "展开正文"),
                MiHomeVoice.match("米家", FIND.code, null));
        assertEquals(new MiHomeVoice.Match(FIND, "标题"),
                MiHomeVoice.match(null, null, FIND.code));
        assertEquals(CarAction.FIND, FIND.action);
        assertNull(TEST.action);
        assertNull(MiHomeVoice.match("手机通知 " + FIND.code, null, null));
        assertNull(MiHomeVoice.match("GARAGE_V1:UNKNOWN", null, null));
        assertNull(MiHomeVoice.match(TEST.code, null, FIND.code));
        assertNull(MiHomeVoice.match(TEST.code, "LYNKCO_V1:TEST", null));
    }

    @Test public void everyGalaxyCarActionHasAnExactVoiceCode() {
        EnumSet<CarAction> mapped = EnumSet.noneOf(CarAction.class);
        for (MiHomeVoice.Command command : MiHomeVoice.commands("GALAXY_V1")) {
            assertEquals(command, MiHomeVoice.match(command.code, null, null).command());
            if (command.action != null) mapped.add(command.action);
        }
        EnumSet<CarAction> galaxy = EnumSet.allOf(CarAction.class);
        galaxy.removeIf(action -> action.id.startsWith("lynk_") || action == CarAction.WINDOW_TOGGLE);
        assertEquals(galaxy, mapped);
        assertEquals(13, MiHomeVoice.commands("GALAXY_V1").length);
    }

    @Test public void oldAndNewGalaxyCodesShareOneAuthorizedNamespaceAndRepeatWindow() {
        String legacyFind = "GARAGE_V1:FIND";
        assertEquals(FIND, MiHomeVoice.match("GALAXY_V1", legacyFind, FIND.code, null).command());
        assertNull(MiHomeVoice.match("GALAXY_V1", legacyFind, "GALAXY_V1:LOCK", null));
        assertNull(MiHomeVoice.match("GEELY_V1", "GEELY_V1:FIND", legacyFind, null));
        assertNull(MiHomeVoice.match("LYNKCO_V1", FIND.code, "LYNKCO_V1:TEST", null));

        VoiceIngress ingress = new VoiceIngress();
        long now = 60_000;
        VoiceIngress.Accepted accepted = ingress.receive(BrandConfig.GALAXY,
                new VoiceAdapter.Notice(MiHomeVoice.PACKAGE, "legacy", now, legacyFind, null, null),
                (source, brand) -> true, now, 0);
        assertEquals("GALAXY_V1", accepted.proposal().namespace());
        assertNull(receive(ingress, "new-code", now + 1, now + 1, 1, FIND));
    }

    @Test public void lockAndUnlockOnlyUseTheCorrectButtonDirection() {
        assertEquals(CarAction.LOCK, LOCK.action);
        assertEquals(CarAction.LOCK, UNLOCK.action);
        assertEquals("", LOCK.directionBlock(ControlDirection.LOCK));
        assertEquals("", UNLOCK.directionBlock(ControlDirection.UNLOCK));
        assertFalse(LOCK.directionBlock(ControlDirection.UNLOCK).isEmpty());
        assertFalse(UNLOCK.directionBlock(ControlDirection.LOCK).isEmpty());
        assertFalse(UNLOCK.directionBlock(null).isEmpty());
    }

    @Test public void namedWindowOpeningCommandsNeverUseTheClosingDirection() {
        for (MiHomeVoice.Command command : new MiHomeVoice.Command[]{WINDOW_OPEN, WINDOW_VENT}) {
            assertEquals("", command.directionBlock(ControlDirection.OPEN));
            assertFalse(command.directionBlock(ControlDirection.CLOSE).isEmpty());
            assertFalse(command.directionBlock(null).isEmpty());
        }
    }

    @Test public void onlyFreshPostsAreAccepted() {
        VoiceIngress voice = new VoiceIngress();
        long now = 60_000;
        assertNull(receive(voice, "old", now - VoiceIngress.MAX_AGE_MS - 1, now, 0, TEST));
        assertNull(receive(voice, "future", now + 1, now, 0, FIND));
        assertNotNull(receive(voice, "fresh", now - VoiceIngress.MAX_AGE_MS, now, 0, TEST));
    }

    @Test public void aRepeatedNotificationNeverStartsAnotherDispatchWithinItsLifetime() {
        VoiceIngress voice = new VoiceIngress();
        assertNotNull(receive(voice, "mi-home-alert", 60_000, 60_000, 100, FIND));
        assertNull(receive(voice, "mi-home-alert", 60_000, 75_000, 15_100, FIND));
        assertNotNull(receive(voice, "mi-home-alert", 75_000, 75_000, 15_100, FIND));
    }

    @Test public void repeatWindowOnlySuppressesTheSameCommand() {
        VoiceIngress voice = new VoiceIngress();
        long now = 60_000;
        assertNotNull(receive(voice, "first", now, now, 0, FIND));
        assertNull(receive(voice, "redelivery", now + 1, now + 1, 1, FIND));
        assertNotNull(receive(voice, "test", now + 1, now + 1, 1, TEST));
        assertNotNull(receive(voice, "other", now + 1, now + 1, 1, LOCK));
        long repeat = VoiceIngress.REPEAT_MS;
        assertNull(receive(voice, "redelivery", now + 1, now + repeat, repeat, FIND));
        assertNotNull(receive(voice, "new-find", now + repeat, now + repeat, repeat, FIND));
    }

    @Test public void anotherSourceOrBrandCannotSubmitMiHomeControl() {
        VoiceIngress ingress = new VoiceIngress();
        for (String source : new String[]{"com.xiaomi.smarthome.other", OppoVoiceAdapter.PACKAGE}) {
            assertNull(ingress.receive(BrandConfig.GALAXY,
                    new VoiceAdapter.Notice(source, "notice", 60_000, UNLOCK.code, null, null),
                    (entry, brand) -> true, 60_000, 0));
        }
        assertNull(ingress.receive(BrandConfig.GEELY,
                new VoiceAdapter.Notice(MiHomeVoice.PACKAGE, "notice", 60_000, UNLOCK.code, null, null),
                (entry, brand) -> true, 60_000, 0));
        VoiceIngress.Accepted accepted = receive(ingress, "notice", 60_000, 60_000, 0, UNLOCK);
        assertEquals(CarAction.LOCK, accepted.proposal().action());
        assertEquals(ControlDirection.UNLOCK, accepted.proposal().direction());
        assertEquals(ActionRouter.VoiceRoute.LEGACY_MI_HOME_CONTROL,
                ActionRouter.classifyVoice(accepted.proposal(), BrandConfig.GALAXY));
    }

    private static VoiceIngress.Accepted receive(VoiceIngress ingress, String key, long postedAt, long now,
                                                 long elapsed, MiHomeVoice.Command command) {
        return ingress.receive(BrandConfig.GALAXY,
                new VoiceAdapter.Notice(MiHomeVoice.PACKAGE, key, postedAt, command.code, null, null),
                (source, brand) -> source == ModuleRegistry.Voice.MI_HOME, now, elapsed);
    }
}
