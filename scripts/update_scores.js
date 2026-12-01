/**
 * Recomputes everyone's reputation score from all the ratings.
 *
 *   node scripts/update_scores.js           prints what it would write, and changes nothing
 *   node scripts/update_scores.js --write   writes reputation/{uid}, and deletes the ones that no longer apply
 *
 * Needs `npm install` in scripts/, and a service account key saved as scripts/serviceAccountKey.json
 * (Firebase Console -> Project Settings -> Service Accounts). Never commit the key.
 */

const admin = require('firebase-admin');
const { computeReputation } = require('./reputation');

const BATCH_SIZE = 400; // Firestore takes at most 500 writes in a batch

function initialize() {
  try {
    const serviceAccount = require('./serviceAccountKey.json');
    admin.initializeApp({
      credential: admin.credential.cert(serviceAccount)
    });
  } catch (e) {
    // Fallback to default application credentials if available
    admin.initializeApp({
      projectId: 'tablefor-b8d20'
    });
  }
  return admin.firestore();
}

async function readGroups(db) {
  const snapshot = await db.collection('dinner_groups').get();
  return snapshot.docs.map((doc) => ({
    id: doc.id,
    status: doc.get('status'),
    memberIds: doc.get('memberIds'),
  }));
}

/** Every rating under a dinner group. Other collections named `ratings`, such as October's, are left out. */
async function readRatings(db) {
  const snapshot = await db.collectionGroup('ratings').get();
  return snapshot.docs
    .filter((doc) => doc.ref.parent.parent?.parent.path === 'dinner_groups')
    .map((doc) => ({ id: doc.id, groupId: doc.ref.parent.parent.id, data: doc.data() }));
}

function printResults(results) {
  const round = (value) => (value === null ? '-' : Number(value.toFixed(2)));
  const rows = Object.entries(results).sort(([a], [b]) => a.localeCompare(b)).map(([userId, numbers]) => ({
    userId,
    score: round(numbers.score),
    punctuality: round(numbers.punctuality),
    friendliness: round(numbers.friendliness),
    reliability: round(numbers.reliability),
    ratings: numbers.ratingCount,
    raters: numbers.raterCount,
    dinners: numbers.dinnerCount,
    noShows: numbers.noShowCount,
  }));
  if (rows.length === 0) console.log('No ratings count yet.');
  else console.table(rows);
}

async function writeResults(db, results, staleIds) {
  const reputation = db.collection('reputation');
  const writes = [
    ...Object.entries(results).map(([userId, numbers]) => (batch) => batch.set(reputation.doc(userId), {
      ...numbers,
      updatedAt: admin.firestore.FieldValue.serverTimestamp(),
    })),
    ...staleIds.map((userId) => (batch) => batch.delete(reputation.doc(userId))),
  ];
  for (let i = 0; i < writes.length; i += BATCH_SIZE) {
    const batch = db.batch();
    for (const write of writes.slice(i, i + BATCH_SIZE)) write(batch);
    await batch.commit();
  }
}

async function updateScores(db, write) {
  const [groups, ratings, existing] = await Promise.all([
    readGroups(db),
    readRatings(db),
    db.collection('reputation').listDocuments(),
  ]);
  const results = computeReputation(groups, ratings);
  const staleIds = existing.map((ref) => ref.id).filter((id) => !Object.hasOwn(results, id));

  console.log(`${groups.length} groups, ${ratings.length} ratings, ${Object.keys(results).length} people rated.`);
  printResults(results);
  if (staleIds.length > 0) console.log(`No longer rated: ${staleIds.join(', ')}`);

  if (!write) {
    console.log('Nothing was changed. Run it with --write to save these scores.');
    return;
  }
  await writeResults(db, results, staleIds);
  console.log(`Wrote ${Object.keys(results).length} and deleted ${staleIds.length} reputation documents.`);
}

if (require.main === module) {
  updateScores(initialize(), process.argv.includes('--write')).catch((error) => {
    console.error(error);
    process.exitCode = 1;
  });
}

module.exports = { updateScores };
