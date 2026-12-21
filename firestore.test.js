const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validUserPayload(uid, peerId, now = new Date(Date.now() - 1000)) {
  return {
    userId: uid,
    primaryPeerId: peerId,
    displayName: "MUR-Test",
    createdAt: now,
    updatedAt: now,
  };
}

function validDevicePayload(uid, peerId, now = new Date(Date.now() - 1000)) {
  return {
    userId: uid,
    peerId,
    displayName: "MUR-Pixel",
    sigPublicKey: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE1234567890abcdef",
    kaPublicKey: "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEfedcba0987654321",
    fingerprint: "0123456789abcdef0123456789abcdef",
    createdAt: now,
    updatedAt: now,
  };
}

function validPacketPayload(senderUid, recipientUid, fromPid = "peer_alice_1") {
  return {
    v: 1,
    sid: "sess_1234567890",
    fromPid,
    fromFp: "0123456789abcdef0123456789abcdef",
    senderUid,
    recipientUid,
    seq: 1,
    total: 1,
    idx: 0,
    dataB64: "AQIDBAUGBwgJCgsMDQ4PEA",
    createdAt: new Date(Date.now() - 1000),
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated context: cannot read or write any collection", async () => {
  const unauth = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauth.collection("users").doc(ALICE_UID).get());
  await assertFails(unauth.collection("users").get());
  await assertFails(unauth.collection("users").doc(ALICE_UID).set(validUserPayload(ALICE_UID, "peer_a1")));
  await assertFails(
    unauth.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1")
      .set(validPacketPayload(ALICE_UID, BOB_UID))
  );
});

test("Owner user profile and swarm_devices CRUD + cross-user isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Create Alice user & device
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserPayload(ALICE_UID, "peer_alice_1"))
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("swarm_devices").doc("peer_alice_1")
      .set(validDevicePayload(ALICE_UID, "peer_alice_1"))
  );

  // Partial update on user and device succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      displayName: "MUR-Alice-2",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("swarm_devices").doc("peer_alice_1").update({
      displayName: "MUR-Alice-New",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // List swarm_devices works for owner (matching repository query)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("swarm_devices").get()
  );

  // Bob CANNOT read/list Alice's user doc or swarm_devices
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("swarm_devices").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("swarm_devices").doc("peer_alice_1").get()
  );

  // Ghost field & immutable key tampering rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("swarm_devices").doc("peer_alice_1").update({
      fingerprint: "ffffffffffffffff",
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).set(validUserPayload(ALICE_UID, "peer_alice_1", new Date(Date.now() + 60000)))
  );
});

test("Swarm inbox: Alice can send encrypted packet to existing Bob; only Bob can read/list/delete", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Sending before Bob exists must fail (exists(/users/bob) guard)
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_early")
      .set(validPacketPayload(ALICE_UID, BOB_UID))
  );

  // Bob creates his root user doc
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).set(validUserPayload(BOB_UID, "peer_bob_1"))
  );

  // Alice sends valid packet into Bob's swarm_inbox
  await assertSucceeds(
    aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1")
      .set(validPacketPayload(ALICE_UID, BOB_UID))
  );

  // Spoofed senderUid fails
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_spoof")
      .set(validPacketPayload(BOB_UID, BOB_UID))
  );

  // Bob CAN read his own packet; Alice CANNOT read, list, update, or delete packets in Bob's inbox
  await assertSucceeds(bobDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1").get());
  // (sanity: aliceDb on BOB's inbox fails)
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1").delete());

  // Bob cannot mutate packet in-place, CAN list (matching orderBy query) and delete after consuming
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1").update({ seq: 2 })
  );
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("swarm_inbox").orderBy("createdAt").limit(100).get()
  );
  await assertSucceeds(
    bobDb.collection("users").doc(BOB_UID).collection("swarm_inbox").doc("pkt_1").delete()
  );
});
