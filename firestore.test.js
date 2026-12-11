const { describe, it, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");
const {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails,
} = require("@firebase/rules-unit-testing");

const PROJECT_ID = "com-example-streamapp-20143";
const EMULATOR_HOST = "127.0.0.1";
const EMULATOR_PORT = 8085;

let testEnv;

function nowDate() {
  return new Date(Date.now() - 1000);
}

function makeProfile(uid, overrides = {}) {
  const ts = nowDate();
  return {
    userId: uid,
    displayName: "ASL Listener",
    photoUrl: "https://lh3.googleusercontent.com/a/example",
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makePlaylist(uid, overrides = {}) {
  const ts = nowDate();
  return {
    userId: uid,
    name: "Late Night Vibes",
    description: "Chill beats",
    thumbnailUrl: "",
    browseId: "",
    songIds: ["song_1", "song_2"],
    songCount: 2,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makeFavorite(uid, songId, overrides = {}) {
  const ts = nowDate();
  return {
    userId: uid,
    songId,
    title: "Midnight Echo",
    artistName: "ASL Artist",
    albumName: "Night Tapes",
    thumbnailUrl: "https://i.ytimg.com/vi/abc/hqdefault.jpg",
    durationSec: 215,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

function makeSettings(uid, overrides = {}) {
  const ts = nowDate();
  return {
    userId: uid,
    darkMode: "ON",
    pureBlack: true,
    dynamicTheme: true,
    audioQuality: "AUTO",
    performanceMode: "AUTO",
    showLyrics: true,
    audioNormalization: true,
    skipSilence: false,
    autoLoadMore: true,
    dataSaver: false,
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

describe("ASL Beats Firestore Security Rules", () => {
  before(async () => {
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        host: EMULATOR_HOST,
        port: EMULATOR_PORT,
        rules: fs.readFileSync("firestore.rules", "utf8"),
      },
    });
  });

  after(async () => {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async () => {
    await testEnv.clearFirestore();
  });

  it("denies all unauthenticated reads and writes across all paths", async () => {
    const unauthDb = testEnv.unauthenticatedContext().firestore();
    await assertFails(unauthDb.doc("users/alice").get());
    await assertFails(unauthDb.doc("users/alice").set(makeProfile("alice")));
    await assertFails(unauthDb.collection("users/alice/playlists").get());
    await assertFails(unauthDb.doc("users/alice/playlists/pl_1").set(makePlaylist("alice")));
    await assertFails(unauthDb.collection("users/alice/favorites").get());
    await assertFails(unauthDb.doc("users/alice/favorites/song_1").set(makeFavorite("alice", "song_1")));
    await assertFails(unauthDb.doc("users/alice/settings/preferences").get());
    await assertFails(unauthDb.doc("users/alice/settings/preferences").set(makeSettings("alice")));
    await assertFails(unauthDb.doc("unknownCollection/doc1").get());
  });

  it("enforces owner-only access on /users/{userId} and blocks user listing", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore();
    const bobDb = testEnv.authenticatedContext("bob").firestore();

    await assertSucceeds(aliceDb.doc("users/alice").set(makeProfile("alice")));
    await assertSucceeds(aliceDb.doc("users/alice").get());
    await assertFails(aliceDb.collection("users").get());

    // Cross-user denied
    await assertFails(bobDb.doc("users/alice").get());
    await assertFails(bobDb.doc("users/alice").set(makeProfile("alice")));
    await assertFails(bobDb.doc("users/alice").delete());

    // Valid update preserves createdAt and userId
    await assertSucceeds(
      aliceDb.doc("users/alice").update({
        displayName: "Updated Alice",
        updatedAt: nowDate(),
      })
    );

    // Mutating createdAt or injecting extra fields fails
    await assertFails(
      aliceDb.doc("users/alice").update({
        createdAt: new Date(Date.now() - 50000),
        updatedAt: nowDate(),
      })
    );
    await assertFails(
      aliceDb.doc("users/alice").update({
        isAdmin: true,
        updatedAt: nowDate(),
      })
    );
  });

  it("allows owner CRUD & list on playlists and validates schema bounds", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore();
    const bobDb = testEnv.authenticatedContext("bob").firestore();

    const plRef = aliceDb.doc("users/alice/playlists/LP_test01");
    await assertSucceeds(plRef.set(makePlaylist("alice")));
    await assertSucceeds(plRef.get());
    await assertSucceeds(aliceDb.collection("users/alice/playlists").get());

    // Valid update
    await assertSucceeds(
      plRef.update({
        name: "Roadtrip Mix",
        songIds: ["song_1", "song_2", "song_3"],
        songCount: 3,
        updatedAt: nowDate(),
      })
    );

    // Mismatched songCount vs songIds size fails
    await assertFails(
      plRef.update({
        songIds: ["song_1"],
        songCount: 3,
        updatedAt: nowDate(),
      })
    );

    // Empty name or extra field fails
    await assertFails(
      aliceDb.doc("users/alice/playlists/LP_bad1").set(makePlaylist("alice", { name: "" }))
    );
    await assertFails(
      aliceDb.doc("users/alice/playlists/LP_bad2").set(makePlaylist("alice", { extraField: "nope" }))
    );

    // Cross-user access denied
    await assertFails(bobDb.collection("users/alice/playlists").get());
    await assertFails(bobDb.doc("users/alice/playlists/LP_test01").get());
    await assertFails(bobDb.doc("users/alice/playlists/LP_test01").delete());

    // Owner delete succeeds
    await assertSucceeds(plRef.delete());
  });

  it("allows owner CRUD & list on favorites and validates songId consistency", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore();
    const bobDb = testEnv.authenticatedContext("bob").firestore();

    const favRef = aliceDb.doc("users/alice/favorites/dQw4w9WgXcQ");
    await assertSucceeds(favRef.set(makeFavorite("alice", "dQw4w9WgXcQ")));
    await assertSucceeds(favRef.get());
    await assertSucceeds(aliceDb.collection("users/alice/favorites").get());

    // Mismatched songId vs docId fails
    await assertFails(
      aliceDb.doc("users/alice/favorites/track_A").set(makeFavorite("alice", "track_B"))
    );

    // Out-of-range duration fails
    await assertFails(
      aliceDb.doc("users/alice/favorites/track_C").set(makeFavorite("alice", "track_C", { durationSec: -5 }))
    );

    // Valid update
    await assertSucceeds(
      favRef.update({
        title: "Midnight Echo (Remastered)",
        updatedAt: nowDate(),
      })
    );

    // Cross-user denied
    await assertFails(bobDb.collection("users/alice/favorites").get());
    await assertFails(bobDb.doc("users/alice/favorites/dQw4w9WgXcQ").delete());

    // Owner delete succeeds
    await assertSucceeds(favRef.delete());
  });

  it("allows owner CRUD on settings/preferences and blocks arbitrary setting doc IDs", async () => {
    const aliceDb = testEnv.authenticatedContext("alice").firestore();
    const bobDb = testEnv.authenticatedContext("bob").firestore();

    const settingsRef = aliceDb.doc("users/alice/settings/preferences");
    await assertSucceeds(settingsRef.set(makeSettings("alice")));
    await assertSucceeds(settingsRef.get());
    await assertSucceeds(aliceDb.collection("users/alice/settings").get());

    // Arbitrary setting document ID denied
    await assertFails(aliceDb.doc("users/alice/settings/other").set(makeSettings("alice")));

    // Valid update
    await assertSucceeds(
      settingsRef.update({
        performanceMode: "ON",
        pureBlack: false,
        updatedAt: nowDate(),
      })
    );

    // Reject injecting secrets/API keys
    await assertFails(
      settingsRef.update({
        geminiApiKey: "secret",
        updatedAt: nowDate(),
      })
    );

    // Cross-user denied
    await assertFails(bobDb.doc("users/alice/settings/preferences").get());
    await assertFails(bobDb.doc("users/alice/settings/preferences").set(makeSettings("alice")));
  });
});
