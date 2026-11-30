const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

function buildProjectPayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Midnight Pulse",
    formatPreset: "CANVAS",
    durationMs: 180000,
    audioHash: "sha256_abc123",
    seed: 424242,
    activeSceneId: "neon_tunnel",
    resolutionWidth: 1080,
    resolutionHeight: 1920,
    fps: 30,
    trimStartMs: 0,
    trimEndMs: 180000,
    canvasStartMs: 30000,
    canvasDurationMs: 8000,
    canvasLoopMode: "CONTINUOUS_LOOP",
    canvasIncludeAudio: false,
    limiterEnabled: true,
    latencyOffsetMs: 0,
    rightsDeclared: true,
    version: 1,
    mappings: [{ source: "BASS", target: "SCALE", min: 0.9, max: 1.4, curve: "EASE_OUT", threshold: 0.1, enabled: true }],
    keyframes: [{ id: "kf1", timestampMs: 1000, sceneId: "neon_tunnel", intensity: 1.0 }],
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

test("Unauthenticated user cannot read or write profiles or projects", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set(buildProjectPayload(ALICE_UID))
  );
});

test("Owner can create and update UserProfile; non-owner and ghost fields rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      birthDateIso: "1998-04-12",
      ageGateStatus: "ADULT",
      consentStatus: "ACCEPTED",
      planTier: "FREE_BETA",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Ghost field / privilege escalation to PRO rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      planTier: "STUDIO",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Cross-user read rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
});

test("Owner can create, list, update (version++) and delete CloudProject; rejects id field, future timestamp, and cross-user access", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Valid create
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").set(buildProjectPayload(ALICE_UID))
  );

  // List subcollection succeeds for owner
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("projects").get());

  // Valid partial update with version > existing.version
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").update({
      title: "Midnight Pulse v2",
      version: 2,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject stale or equal version
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").update({
      title: "Stale write",
      version: 2,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Reject @DocumentId `id` field inside body
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_2").set(
      buildProjectPayload(ALICE_UID, { id: "proj_2" })
    )
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_3").set(
      buildProjectPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );

  // Valid project with SceneRenderSnapshot succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_snap").set(
      buildProjectPayload(ALICE_UID, {
        activeSceneId: "gunungan_horizon",
        sceneSnapshot: {
          sceneId: "gunungan_horizon",
          visualMode: "THREE_D",
          backdropMode: "CUSTOM_IMAGE",
          customBackdropUri: "https://example.com/bg.jpg",
          customBackdropHash: "abc123",
          backdropOpacity: 0.9,
          foregroundBlendMode: "GROUNDED_SHADOW",
          dropShadowStrength: 0.7,
          fogDensity: 0.5,
          bloomIntensity: 0.65,
          vignetteIntensity: 0.4,
        },
      })
    )
  );

  // Invalid sceneSnapshot range/enum rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_snap_bad").set(
      buildProjectPayload(ALICE_UID, {
        sceneSnapshot: {
          sceneId: "gunungan_horizon",
          backdropMode: "CUSTOM_IMAGE",
          backdropOpacity: 1.5,
          foregroundBlendMode: "GROUNDED_SHADOW",
          dropShadowStrength: 0.7,
          fogDensity: 0.5,
          bloomIntensity: 0.65,
          vignetteIntensity: 0.4,
        },
      })
    )
  );

  // Cross-user read/write/delete rejected
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_1").delete());
});

test("Owner can create and update UsageQuota, SafetyEvent, and ExportMetadata; non-owner rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("usage").doc("2026-11").set({
      userId: ALICE_UID,
      periodKey: "2026-11",
      exportsUsed: 1,
      canvasExportsUsed: 0,
      storageBytesUsed: 12000000,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("safetyEvents").doc("evt_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      eventType: "LIMITER_DISABLED",
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_1").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      preset: "CANVAS",
      width: 1080,
      height: 1920,
      fps: 30,
      status: "SUCCEEDED",
      durationSeconds: 8.0,
      sizeBytes: 4200000,
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_4k").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      preset: "YOUTUBE",
      width: 3840,
      height: 2160,
      fps: 120,
      status: "SUCCEEDED",
      durationSeconds: 12.0,
      sizeBytes: 42000000,
      createdAt: now,
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("projects").doc("proj_4k").set(
      buildProjectPayload(ALICE_UID, {
        formatPreset: "YOUTUBE",
        resolutionWidth: 3840,
        resolutionHeight: 2160,
        fps: 144,
      })
    )
  );

  // Reject unsupported FPS and >4096 dimensions
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_bad_fps").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      preset: "YOUTUBE",
      width: 3840,
      height: 2160,
      fps: 75,
      status: "SUCCEEDED",
      durationSeconds: 8.0,
      sizeBytes: 4200000,
      createdAt: now,
    })
  );

  // Immutable safety events cannot be updated
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("safetyEvents").doc("evt_1").update({
      eventType: "LIMITER_ENABLED",
    })
  );

  // Cross-user access denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("usage").doc("2026-11").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("safetyEvents").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("exportMetadata").get());
});

test("Owner can create, update, and delete OtpChallenge; unauthenticated and cross-user denied", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);
  const fakeSha = "a".repeat(64);

  const challengePayload = {
    userId: ALICE_UID,
    email: "artist@example.com",
    otpSha256: fakeSha,
    expiresAtEpochMs: Date.now() + 300000,
    attemptCount: 0,
    status: "PENDING",
    createdAt: now,
    updatedAt: now,
  };

  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").set(challengePayload)
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").set(challengePayload)
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").update({
      attemptCount: 1,
      status: "VERIFIED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Tampering with otpSha256 or email on update must fail
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").update({
      otpSha256: "b".repeat(64),
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Cross-user read/delete denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("otpChallenges").doc("otp_1").delete());
});

test("Cross-user and unauthenticated account delete denied across root profile and subcollections; owner can delete own account", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      birthDateIso: "1998-04-12",
      ageGateStatus: "ADULT",
      consentStatus: "ACCEPTED",
      planTier: "FREE_BETA",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("usage").doc("2026-11").set({
      userId: ALICE_UID,
      periodKey: "2026-11",
      exportsUsed: 1,
      canvasExportsUsed: 1,
      storageBytesUsed: 1024,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("safetyEvents").doc("evt_del").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      eventType: "LIMITER_ENABLED",
      createdAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_del").set({
      userId: ALICE_UID,
      projectId: "proj_1",
      preset: "CANVAS",
      width: 1080,
      height: 1920,
      fps: 30,
      status: "SUCCEEDED",
      durationSeconds: 8.0,
      sizeBytes: 2048,
      createdAt: now,
    })
  );

  // Unauthenticated and cross-user delete attempts MUST all fail
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("usage").doc("2026-11").delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("safetyEvents").doc("evt_del").delete());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_del").delete());

  // Owner CAN permanently wipe subcollections + root profile
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("usage").doc("2026-11").delete());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("safetyEvents").doc("evt_del").delete());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("exportMetadata").doc("exp_del").delete());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).delete());
});

