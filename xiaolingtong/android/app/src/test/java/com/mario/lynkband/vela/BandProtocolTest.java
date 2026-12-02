// Adapted for 小领通 from zjs215/geely-band-control (Apache-2.0).
package com.mario.lynkband.vela;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.EOFException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class BandProtocolTest {
    private static final byte[] TEST_KEY = hex("00112233445566778899aabbccddeeff");

    @Test(timeout = 10000)
    public void olderVersionRetriesOnceAndVerifiesAgainWhenRepairReceiptIsLost() throws Exception {
        AtomicInteger queries = new AtomicInteger();
        AtomicInteger repairs = new AtomicInteger();
        assertEquals(VelaInstaller.Outcome.CONFIRMED, VelaInstaller.finishPending(false, () -> false,
                (stage, percent) -> {}, () -> {
                    return queries.incrementAndGet() > 1;
                }, () -> {
                    repairs.incrementAndGet();
                    throw new VelaInstaller.CheckInstalledVersion(false);
                }));
        assertEquals(1, repairs.get());
        assertEquals(2, queries.get());
    }

    @Test(timeout = 10000)
    public void oneTapRepairsVerifiedOlderWatchUsingTheRpkInstallProtocol() throws Exception {
        assertEquals(VelaInstaller.Outcome.CONFIRMED, VelaInstaller.finishPending(false, () -> false,
                (stage, percent) -> {}, () -> false, () ->
                        exchange(0, false, false, IdleProbe.NONE, false, Peer.REPAIR_FROM_OLDER)
                                == BandProtocol.Result.CONFIRMED));
    }

    @Test(timeout = 10000)
    public void lateUpgradeBeforeRepairSkipsTheSecondPackageTransfer() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED,
                exchange(0, false, false, IdleProbe.NONE, false, Peer.REPAIR_ALREADY_COMPLETED));
    }

    @Test(timeout = 10000)
    public void persistentOldVersionStopsAfterOneRepair() throws Exception {
        AtomicInteger repairs = new AtomicInteger();
        assertEquals(VelaInstaller.Outcome.STILL_OLDER, VelaInstaller.finishPending(false, () -> false,
                (stage, percent) -> {}, () -> false,
                () -> { repairs.incrementAndGet(); return false; }));
        assertEquals(1, repairs.get());
    }

    @Test(timeout = 10000)
    public void unreadableOrAlreadyInstalledVersionDoesNotTriggerAnotherWrite() throws Exception {
        java.util.concurrent.Callable<Boolean> noWrite = () -> { throw new AssertionError("unexpected repair"); };
        assertEquals(VelaInstaller.Outcome.UNCONFIRMED, VelaInstaller.finishPending(false, () -> false,
                (stage, percent) -> {}, () -> { throw new IOException("offline"); }, noWrite));
        assertEquals(VelaInstaller.Outcome.ALREADY_AT_TARGET, VelaInstaller.finishPending(true, () -> false,
                (stage, percent) -> {}, () -> true, noWrite));
    }

    @Test public void acceptsFirstInstallAndUpdatesButRejectsDowngradeAndUnknownVersion() throws Exception {
        BandProtocol.checkVersion(new BandMessages.InstalledApp(false, -1), 49);
        BandProtocol.checkVersion(new BandMessages.InstalledApp(true, 48), 49);
        BandProtocol.checkVersion(new BandMessages.InstalledApp(true, 49), 49);
        org.junit.Assert.assertThrows(InstallFailure.class,
                () -> BandProtocol.checkVersion(new BandMessages.InstalledApp(true, 50), 49));
        org.junit.Assert.assertThrows(InstallFailure.class,
                () -> BandProtocol.checkVersion(new BandMessages.InstalledApp(true, -1), 49));
    }

    @Test
    public void framesAndCryptoMatchReferenceVectors() throws Exception {
        assertEquals(0xbb3d, BandWire.crc16("123456789".getBytes(StandardCharsets.US_ASCII)));
        assertArrayEquals(hex("0801101a1a15f201120a1000000000000000000000000000000000"),
                BandMessages.phoneNonce(new byte[16]));
        assertArrayEquals(hex("0a1000000000000000000000000000000000"), BandMessages.bytes(1, new byte[16]));
        assertArrayEquals(hex("080015000008421a03504f4320e0012a02434e"), BandMessages.deviceInfo(34, "POC", "CN"));
        byte[] key = hex("2b7e151628aed2a6abf7158809cf4f3c");
        byte[] plain = hex("6bc1bee22e409f96e93d7e117393172a");
        assertArrayEquals(hex("eed3267521be8d33e40d8b9a42022d3cb1f7d769"),
                BandProtocol.encryptDeviceInfo(key, hex("deadbeef0000000007000000"), plain));
        assertArrayEquals(hex("14f42f3141958835925097f1ac005c504d271f9022197c014f5a8dee8f83adaf"),
                BandProtocol.crypt(key, BandMessages.join(plain, plain)));
    }

    @Test
    public void readerSkipsLegacyGreetingAndBadChecksum() throws Exception {
        byte[] corrupt = BandWire.encode(BandWire.DATA, 4, new byte[]{1, 2});
        corrupt[corrupt.length - 1] ^= 1;
        byte[] stream = BandMessages.join(hex("badcfe00a500"), corrupt,
                BandWire.encode(BandWire.DATA, 5, new byte[]{3, 4}));
        BandWire.Frame frame = BandWire.decode(new DataInputStream(new ByteArrayInputStream(stream)));
        assertEquals(5, frame.sequence());
        assertArrayEquals(new byte[]{3, 4}, frame.payload());
    }

    @Test(timeout = 10000)
    public void installsWithBandReceiptDuringLastTransferWindow() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(true, false));
    }

    @Test(timeout = 10000)
    public void reportsOnlyTransmissionWhenBandClosesWithoutReceipt() throws Exception {
        assertEquals(BandProtocol.Result.SENT, exchange(false, false));
    }

    @Test(timeout = 10000)
    public void usesNegotiatedWindowAndResendsOnlyTheRejectedSuffix() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(0, true, false, IdleProbe.NONE, true));
    }

    @Test(timeout = 10000)
    public void sppPeerAdvertisingThreeCanRequireAnAckAfterTwoLargeParts() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED,
                exchange(0, false, false, IdleProbe.NONE, false, Peer.SMALL_BUFFER));
    }

    @Test(timeout = 10000)
    public void sppDisconnectShowsTheLastAcknowledgedPart() {
        InstallFailure failure = assertThrows(InstallFailure.class,
                () -> exchange(0, false, false, IdleProbe.NONE, false, Peer.CLOSE_AFTER_TWO));
        assertTrue(failure.getMessage(), failure.getMessage().contains("SPP V2"));
        assertTrue(failure.getMessage(), failure.getMessage().contains("已确认 2/20"));
    }

    @Test(timeout = 15000)
    public void oneTapReconnectsAfterFiveAcksAndResumesFromWatchOffset() throws Exception {
        AtomicInteger sessions = new AtomicInteger();
        boolean installed = VelaInstaller.sendClassicRecovering(VelaInstaller.Mode.AUTO, () -> false,
                (stage, percent) -> {}, mode -> {
                    boolean first = sessions.incrementAndGet() == 1;
                    assertEquals(first ? VelaInstaller.Mode.AUTO : VelaInstaller.Mode.SPP_V2, mode);
                    return exchange(0, false, false, IdleProbe.NONE, false,
                            first ? Peer.CLOSE_AFTER_FIVE : Peer.RETAINED) == BandProtocol.Result.CONFIRMED;
                });
        assertTrue(installed);
        assertEquals(2, sessions.get());
    }

    @Test(timeout = 10000)
    public void lastAckLossCanBeCheckedWithAnAppListOnlySession() throws Exception {
        assertThrows(BandProtocol.FinalAckMissing.class, () ->
                exchange(0, false, false, IdleProbe.NONE, false, Peer.CLOSE_AFTER_LAST));
        assertEquals(BandProtocol.Result.CONFIRMED,
                exchange(0, false, false, IdleProbe.NONE, false, Peer.VERSION_QUERY_ONLY));
        assertEquals(VelaInstaller.Outcome.CONFIRMED, VelaInstaller.Outcome.readback(true, false));
        assertEquals(VelaInstaller.Outcome.ALREADY_AT_TARGET, VelaInstaller.Outcome.readback(true, true));
        assertEquals(VelaInstaller.Outcome.UNCONFIRMED, VelaInstaller.Outcome.readback(false, false));
    }

    @Test(timeout = 10000)
    public void neverRestartsAfterFinalWriteOrExplicitRejection() {
        for (Peer peer : new Peer[]{Peer.CLOSE_AFTER_LAST, Peer.REJECT_THIRD}) {
            AtomicInteger sessions = new AtomicInteger();
            assertThrows(InstallFailure.class, () -> VelaInstaller.sendClassicRecovering(
                    VelaInstaller.Mode.SPP_V2, () -> false, (stage, percent) -> {}, mode -> {
                        sessions.incrementAndGet();
                        return exchange(1, false, false, IdleProbe.NONE, false, peer) == BandProtocol.Result.CONFIRMED;
                    }));
            assertEquals(1, sessions.get());
        }
    }

    @Test(timeout = 10000)
    public void cancellationAndSecondDisconnectEndRecovery() {
        for (boolean cancelled : new boolean[]{true, false}) {
            AtomicInteger sessions = new AtomicInteger();
            assertThrows(IOException.class, () -> VelaInstaller.sendClassicRecovering(
                    VelaInstaller.Mode.AUTO, () -> cancelled, (stage, percent) -> {}, mode -> {
                        sessions.incrementAndGet();
                        throw new BandProtocol.PartialTransferClosed("中途断线", new EOFException());
                    }));
            assertEquals(cancelled ? 1 : 2, sessions.get());
        }
    }

    @Test
    public void usesInstallPrepareSliceWhenMassReplyOmitsIt() {
        assertEquals(96, BandProtocol.transferSlice(96, 1024));
        assertEquals(1024, BandProtocol.transferSlice(0, 1024));
        assertEquals(4096, BandProtocol.transferSlice(0, 0));
    }

    @Test
    public void distinguishesExplicitAuthenticationFromEmptyOrRejectedReplies() throws Exception {
        assertEquals(BandMessages.AuthStatus.APPROVED, BandMessages.authConfirmation(authConfirmation(1)).status());
        assertEquals(BandMessages.AuthStatus.REJECTED, BandMessages.authConfirmation(authConfirmation(0)).status());
        assertEquals(BandMessages.AuthStatus.UNSPECIFIED, BandMessages.authConfirmation(hex("0801101b1a00")).status());
        assertEquals(BandMessages.AuthStatus.APPROVED, BandMessages.authConfirmation(hex("080110051a024001")).status());
        assertEquals(BandMessages.AuthStatus.ERROR, BandMessages.authConfirmation(hex("0801101b1a02180a")).status());
        assertEquals(10, BandMessages.authError(hex("0801101a1a02180a"), BandMessages.AUTH_VERIFY));
        assertNull(BandMessages.authConfirmation(hex("08021002")));
    }

    @Test(timeout = 10000)
    public void verifiesAnUnspecifiedAuthReplyWithAnAuthenticatedRead() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(true, false, true));
    }

    @Test(timeout = 10000)
    public void installsOnTheSameSessionAfterAnIdleProbe() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(0, false, false, IdleProbe.REPLY));
    }

    @Test(timeout = 10000)
    public void installsWhenTheIdleProbeTimesOutButTheLinkStaysOpen() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(0, false, false, IdleProbe.NO_REPLY));
    }

    @Test(timeout = 10000)
    public void readsInstalledAppAfterExplicitWearableRejection() throws Exception {
        BandProtocol.InstallRejected result = assertThrows(BandProtocol.InstallRejected.class,
                () -> exchange(1, false, false));
        assertTrue(result.getMessage().contains("代码 1"));
        assertTrue(result.getMessage().contains("版本号为 49"));
    }

    private static BandProtocol.Result exchange(boolean sendReceipt, boolean rejectOnePart) throws Exception {
        return exchange(sendReceipt, rejectOnePart, false);
    }

    private static BandProtocol.Result exchange(boolean sendReceipt, boolean rejectOnePart, boolean emptyConfirmation)
            throws Exception {
        return exchange(sendReceipt ? 0 : -1, rejectOnePart, emptyConfirmation);
    }

    private static BandProtocol.Result exchange(int receiptCode, boolean rejectOnePart, boolean emptyConfirmation)
            throws Exception {
        return exchange(receiptCode, rejectOnePart, emptyConfirmation, IdleProbe.NONE);
    }

    @Test public void installsOverBleWithoutClassicGreeting() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED, exchange(0, false, false, IdleProbe.NONE, true));
    }

    private enum IdleProbe { NONE, REPLY, NO_REPLY }
    @Test(timeout = 10000)
    public void preservesEarlyRejectionWhenPeerClosesBeforeThirdAck() {
        var error = assertThrows(BandProtocol.InstallRejected.class,
                () -> exchange(2, false, false, IdleProbe.NONE, false, Peer.REJECT_THIRD));
        assertTrue(error.getMessage(), error.getMessage().contains("代码 2"));
        assertTrue(error.getMessage(), error.getMessage().contains("已确认 2/20 片"));
    }

    @Test(timeout = 10000)
    public void lastSentBatchIsDistinctFromAcknowledgedPartsAfterFourteen() {
        var error = assertThrows(InstallFailure.class,
                () -> exchange(0, false, false, IdleProbe.NONE, false, Peer.CLOSE_AFTER_SIXTEEN));
        String message = error.getMessage();
        assertTrue(message, message.contains("已确认 14/20 片"));
        assertTrue(message, message.contains("第 15 片"));
        assertTrue(message, message.contains("本批已写入至第 16 片"));
        assertTrue(message, message.contains("第 1 次发送"));
        assertTrue(message, message.contains("毫秒"));
    }

    @Test(timeout = 10000)
    public void retriesRpkFromBytesRetainedByDevice() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED,
                exchange(0, false, false, IdleProbe.NONE, false, Peer.RETAINED));
    }

    @Test public void invalidResumeInfoStopsBeforeWritingRpk() throws Exception {
        byte[] id = new byte[16];
        assertThrows(InstallFailure.class, () -> new BandMessages.Response(22, 0, 0, 4096, 1, new byte[0]).resumeOffset(id, 20));
        assertThrows(InstallFailure.class, () -> new BandMessages.Response(22, 0, 0, 4096, 21, id).resumeOffset(id, 20));
        byte[] other = id.clone();
        other[0] = 1;
        assertThrows(InstallFailure.class, () -> new BandMessages.Response(22, 0, 0, 4096, 10, other).resumeOffset(id, 20));
    }

    @Test(timeout = 10000)
    public void finalizesFullyRetainedRpkWithoutResendingFileBytes() throws Exception {
        assertEquals(BandProtocol.Result.CONFIRMED,
                exchange(0, false, false, IdleProbe.NONE, false, Peer.FULLY_RETAINED));
    }

    private enum Peer { REPAIR_FROM_OLDER, REPAIR_ALREADY_COMPLETED, VERSION_QUERY_ONLY, FULLY_RETAINED, RETAINED, NORMAL, SMALL_BUFFER, CLOSE_AFTER_TWO, CLOSE_AFTER_FIVE, CLOSE_AFTER_LAST, REJECT_THIRD, CLOSE_AFTER_SIXTEEN }

    private static BandProtocol.Result exchange(int receiptCode, boolean rejectOnePart, boolean emptyConfirmation,
                                                IdleProbe idleProbe) throws Exception {
        return exchange(receiptCode, rejectOnePart, emptyConfirmation, idleProbe, false);
    }

    private static BandProtocol.Result exchange(int receiptCode, boolean rejectOnePart, boolean emptyConfirmation,
                                                IdleProbe idleProbe, boolean ble) throws Exception {
        return exchange(receiptCode, rejectOnePart, emptyConfirmation, idleProbe, ble, Peer.NORMAL);
    }

    private static BandProtocol.Result exchange(int receiptCode, boolean rejectOnePart, boolean emptyConfirmation,
                                                IdleProbe idleProbe, boolean ble, Peer peer) throws Exception {
        byte[] rpkFixture = new byte[peer == Peer.NORMAL ? 2500 : 239322];
        new Random(5).nextBytes(rpkFixture);
        ExecutorService band = Executors.newSingleThreadExecutor();
        CountDownLatch authenticated = new CountDownLatch(1);
        CountDownLatch idleAcknowledged = new CountDownLatch(1);
        AtomicInteger acknowledgedPercent = new AtomicInteger();
        try (PipedInputStream phoneIn = new PipedInputStream(8192);
             PipedOutputStream bandOut = new PipedOutputStream(phoneIn);
             PipedInputStream bandIn = new PipedInputStream(8192);
             PipedOutputStream phoneOut = new PipedOutputStream(bandIn);
             BandWire wire = new BandWire(phoneIn, phoneOut);
             BandProtocol protocol = new BandProtocol(wire)) {
            Future<?> hardware = band.submit(() -> {
                try (DataInputStream input = new DataInputStream(bandIn); PipedOutputStream output = bandOut) {
                    emulateBand(input, output, rpkFixture, receiptCode, rejectOnePart, emptyConfirmation,
                            authenticated, idleAcknowledged, idleProbe, ble, peer, acknowledgedPercent);
                }
                return null;
            });
            if (ble) {
                protocol.openSession(244);
                protocol.authenticateSession(TEST_KEY, 36, "Test phone");
            } else protocol.authenticate(TEST_KEY, 36, "Test phone");
            authenticated.countDown();
            assertTrue(idleAcknowledged.await(2, TimeUnit.SECONDS));
            if (idleProbe != IdleProbe.NONE) {
                assertEquals(idleProbe == IdleProbe.REPLY, protocol.keepSessionAlive());
            }
            try {
                if (peer == Peer.VERSION_QUERY_ONLY) {
                    boolean matches = protocol.queryInstalledVersion() == 49;
                    hardware.get(2, TimeUnit.SECONDS);
                    return matches ? BandProtocol.Result.CONFIRMED : BandProtocol.Result.SENT;
                }
                BandProtocol.Result result = protocol.install(rpkFixture, 49, (stage, percent) -> {
                    if (percent > 0) acknowledgedPercent.set(percent);
                }, peer == Peer.REPAIR_ALREADY_COMPLETED || peer == Peer.REPAIR_FROM_OLDER);
                hardware.get(2, TimeUnit.SECONDS);
                return result;
            } catch (BandProtocol.InstallRejected rejection) {
                hardware.get(2, TimeUnit.SECONDS);
                assertEquals(peer != Peer.REJECT_THIRD, protocol.transferCompleted());
                throw rejection;
            }
        } finally {
            band.shutdownNow();
        }
    }

    private static void emulateBand(DataInputStream input, PipedOutputStream output, byte[] rpk, int receiptCode,
                                    boolean rejectOnePart, boolean emptyConfirmation,
                                    CountDownLatch authenticated, CountDownLatch idleAcknowledged, IdleProbe idleProbe,
                                    boolean ble, Peer peer, AtomicInteger acknowledgedPercent)
            throws Exception {
        if (!ble) {
            byte[] greeting = new byte[11];
            input.readFully(greeting);
            assertArrayEquals(hex("badcfe00c00300000100ef"), greeting);
        }
        BandWire.Frame start = BandWire.decode(input);
        assertEquals(BandWire.SESSION, start.type());
        assertArrayEquals(hex(ble ? "0101030001000002020000fc03020008000402002823" : "0101030001000002020000fc03020002000402001027"), start.payload());
        byte[] startReply = rejectOnePart ? hex("020302000400") : new byte[]{2};
        if (peer != Peer.NORMAL) startReply = hex("020302000300");
        output.write(BandWire.encode(BandWire.SESSION, 0, startReply));

        BandWire.Frame nonceFrame = nextData(input);
        assertEquals(0, nonceFrame.sequence());
        byte[] phoneNonce = Arrays.copyOfRange(nonceFrame.payload(), nonceFrame.payload().length - 16,
                nonceFrame.payload().length);
        byte[] nonce = hex("ffeeddccbbaa99887766554433221100");
        byte[] material = BandProtocol.sessionMaterial(TEST_KEY, phoneNonce, nonce);
        byte[] toPhone = Arrays.copyOfRange(material, 0, 16);
        byte[] toBand = Arrays.copyOfRange(material, 16, 32);
        Mac hmac = Mac.getInstance("HmacSHA256");
        hmac.init(new SecretKeySpec(toPhone, "HmacSHA256"));
        byte[] proof = hmac.doFinal(BandMessages.join(nonce, phoneNonce));
        reply(output, 1, BandMessages.join(hex("0801101a"), BandMessages.bytes(3, BandMessages.bytes(31,
                BandMessages.join(BandMessages.bytes(1, nonce), BandMessages.bytes(2, proof))))), null);
        BandWire.Frame auth = nextData(input);
        assertEquals(1, auth.sequence());
        assertFalse(auth.payload().length < 4);
        reply(output, 2, emptyConfirmation ? hex("0801101b1a00") : authConfirmation(1), null);
        assertArrayEquals(BandMessages.requestDeviceInfo(), decrypted(nextData(input), toBand));
        byte[] info = BandMessages.join(BandMessages.bytes(2, new byte[]{'1'}), BandMessages.bytes(4, new byte[]{'Q'}));
        byte[] infoReply = BandMessages.join(hex("08021002"), BandMessages.bytes(4, BandMessages.bytes(3, info)));
        reply(output, 3, infoReply, toPhone);
        assertTrue(authenticated.await(2, TimeUnit.SECONDS));
        reply(output, 77, hex("080010001a00"), toPhone);
        BandWire.Frame authAck = BandWire.decode(input);
        assertEquals(BandWire.ACK, authAck.type());
        assertEquals(3, authAck.sequence());
        BandWire.Frame idleAck = BandWire.decode(input);
        assertEquals(BandWire.ACK, idleAck.type());
        assertEquals(77, idleAck.sequence());
        idleAcknowledged.countDown();

        if (idleProbe != IdleProbe.NONE) {
            assertArrayEquals(BandMessages.requestDeviceInfo(), decrypted(nextData(input), toBand));
            if (idleProbe == IdleProbe.REPLY) {
                reply(output, 78, infoReply, toPhone);
                BandWire.Frame probeAck = BandWire.decode(input);
                assertEquals(BandWire.ACK, probeAck.type());
                assertEquals(78, probeAck.sequence());
            }
        }
        assertArrayEquals(BandMessages.requestInstalledApps(), decrypted(nextData(input), toBand));
        byte[] installed = BandMessages.join(BandMessages.bytes(1,
                BandProtocol.APP_PACKAGE.getBytes(StandardCharsets.UTF_8)), BandMessages.number(3, peer == Peer.REPAIR_FROM_OLDER ? 48 : 49));
        reply(output, 42, BandMessages.join(hex("08141000"),
                BandMessages.bytes(22, BandMessages.bytes(1, BandMessages.bytes(1, installed)))), toPhone);
        if (peer == Peer.VERSION_QUERY_ONLY || peer == Peer.REPAIR_ALREADY_COMPLETED) {
            BandWire.Frame ack = BandWire.decode(input);
            assertEquals(BandWire.ACK, ack.type());
            assertEquals(42, ack.sequence());
            return;
        }
        assertArrayEquals(BandMessages.prepareApp(BandProtocol.APP_PACKAGE, rpk.length),
                decrypted(nextData(input), toBand));
        reply(output, 4, hex(rejectOnePart ? "08141001b201061a0408001060" : "08141001b201041a020800"), toPhone);
        byte[] contentId = MessageDigest.getInstance("MD5").digest(rpk);
        assertArrayEquals(BandMessages.prepareTransfer(contentId, rpk.length), decrypted(nextData(input), toBand));
        int slice = peer == Peer.NORMAL ? 96 : 12288;
        int retained = peer == Peer.FULLY_RETAINED ? rpk.length : peer == Peer.RETAINED ? 12345 : 0;
        byte[] resume = retained == 0 ? new byte[0] : BandMessages.join(
                BandMessages.bytes(1, contentId), BandMessages.number(4, retained));
        byte[] massReply = BandMessages.join(BandMessages.number(2, 0), resume,
                rejectOnePart ? new byte[0] : BandMessages.number(5, slice));
        reply(output, 5, BandMessages.join(hex("08161000"),
                BandMessages.bytes(24, BandMessages.bytes(2, massReply))), toPhone);

        ByteArrayOutputStream uploaded = new ByteArrayOutputStream();
        int window = rejectOnePart ? 4 : (ble ? 8 : 2);
        int firstPart = 1;
        if (rejectOnePart) {
            BandWire.Frame[] batch = new BandWire.Frame[window];
            for (int index = 0; index < batch.length; index++) batch[index] = nextData(input);
            output.write(BandWire.encode(BandWire.NAK, batch[1].sequence(), new byte[0]));
            for (int index = 1; index < batch.length; index++) {
                BandWire.Frame resent = nextData(input);
                assertEquals(batch[index].sequence(), resent.sequence());
                assertArrayEquals(batch[index].payload(), resent.payload());
            }
            for (BandWire.Frame frame : batch) uploaded.write(frame.payload(), 6, frame.payload().length - 6);
            output.write(BandWire.encode(BandWire.ACK, batch[batch.length - 1].sequence(), new byte[0]));
            firstPart = window + 1;
        }
        for (int part = firstPart; ; part++) {
            BandWire.Frame frame = nextData(input);
            ByteBuffer bytes = ByteBuffer.wrap(frame.payload()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(2, bytes.get());
            assertEquals(1, bytes.get());
            int count = bytes.getShort() & 0xffff;
            if (peer == Peer.FULLY_RETAINED) assertEquals(1, count);
            else assertTrue(count > 18);
            assertEquals(part, bytes.getShort() & 0xffff);
            if (peer == Peer.CLOSE_AFTER_FIVE && part == 5) {
                output.write(BandWire.encode(BandWire.ACK, frame.sequence(), new byte[0]));
                output.flush();
            }
            if (peer == Peer.CLOSE_AFTER_FIVE && part == 6) return;
            if (peer == Peer.CLOSE_AFTER_LAST && part == count) return;
            if (peer == Peer.CLOSE_AFTER_TWO && part == 3) return;
            if (peer == Peer.CLOSE_AFTER_SIXTEEN && part == 16) return;
            if (peer == Peer.REJECT_THIRD && part == 4) {
                reply(output, 6, BandMessages.join(hex("08141002"), BandMessages.bytes(22,
                        BandMessages.bytes(4, BandMessages.number(1, receiptCode)))), toPhone);
                return;
            }
            // Three of twenty parts fit at startup. In the next burst the peer closes if the
            // sender reaches part six before processing the acknowledgement for part four.
            if (peer == Peer.SMALL_BUFFER && part == 6 && acknowledgedPercent.get() < 20) return;
            uploaded.write(frame.payload(), 6, bytes.remaining());
            if (part == count && receiptCode >= 0) {
                byte[] receipt = BandMessages.join(hex("08141002"), BandMessages.bytes(22,
                        BandMessages.bytes(4, BandMessages.number(1, receiptCode))));
                reply(output, 6, receipt, toPhone);
            }
            if (part % window == 0 || part == count || (peer == Peer.SMALL_BUFFER && part <= 4)) {
                output.write(BandWire.encode(BandWire.ACK, frame.sequence(), new byte[0]));
                output.flush();
            }
            if (part == count) break;
        }
        if (retained > 0) {
            ByteBuffer wire = ByteBuffer.wrap(uploaded.toByteArray()).order(ByteOrder.LITTLE_ENDIAN);
            assertEquals(0, wire.get());
            assertEquals(64, wire.get());
            byte[] id = new byte[16];
            wire.get(id);
            assertArrayEquals(contentId, id);
            assertEquals(rpk.length - retained, wire.getInt());
            byte[] tail = new byte[rpk.length - retained];
            wire.get(tail);
            assertArrayEquals(Arrays.copyOfRange(rpk, retained, rpk.length), tail);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(wire.array(), 0, wire.position());
            assertEquals((int) crc.getValue(), wire.getInt());
            assertFalse(wire.hasRemaining());
        } else {
            assertArrayEquals(BandProtocol.envelope(rpk, contentId), uploaded.toByteArray());
        }
        if (receiptCode >= 0) {
            BandWire.Frame confirmation = BandWire.decode(input);
            assertEquals(BandWire.ACK, confirmation.type());
            assertEquals(6, confirmation.sequence());
        }
        if (receiptCode > 0) {
            assertArrayEquals(BandMessages.requestInstalledApps(), decrypted(nextData(input), toBand));
            byte[] target = BandMessages.join(BandMessages.bytes(1,
                    BandProtocol.APP_PACKAGE.getBytes(StandardCharsets.UTF_8)), BandMessages.number(3, 49));
            byte[] another = BandMessages.bytes(1, "com.example.other".getBytes(StandardCharsets.UTF_8));
            byte[] appList = BandMessages.join(BandMessages.bytes(1, target), BandMessages.bytes(1, another));
            reply(output, 7, BandMessages.join(hex("08141000"),
                    BandMessages.bytes(22, BandMessages.bytes(1, appList))), toPhone);
            BandWire.Frame listAck = BandWire.decode(input);
            assertEquals(BandWire.ACK, listAck.type());
            assertEquals(7, listAck.sequence());
        }
    }

    private static BandWire.Frame nextData(DataInputStream input) throws Exception {
        BandWire.Frame frame;
        do {
            frame = BandWire.decode(input);
        } while (frame.type() == BandWire.ACK);
        assertEquals(BandWire.DATA, frame.type());
        return frame;
    }

    private static byte[] authConfirmation(int result) {
        return BandMessages.join(hex("0801101b"),
                BandMessages.bytes(3, BandMessages.bytes(33, BandMessages.number(1, result))));
    }

    private static byte[] decrypted(BandWire.Frame frame, byte[] key) throws Exception {
        assertEquals(2, frame.payload()[1]);
        return BandProtocol.crypt(key, Arrays.copyOfRange(frame.payload(), 2, frame.payload().length));
    }

    private static void reply(PipedOutputStream output, int seq, byte[] content, byte[] key) throws Exception {
        byte[] data = key == null ? content : BandProtocol.crypt(key, content);
        output.write(BandWire.encode(BandWire.DATA, seq,
                BandMessages.join(new byte[]{1, (byte) (key == null ? 1 : 2)}, data)));
        output.flush();
    }

    private static byte[] hex(String text) {
        byte[] bytes = new byte[text.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
}
