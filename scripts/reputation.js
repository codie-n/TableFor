/**
 * How ratings add up to a reputation score. No Firebase in here, so a script or a Cloud Function can use it.
 */

const CATEGORIES = ['punctuality', 'friendliness', 'reliability'];

const isScore = (value) => Number.isInteger(value) && value >= 1 && value <= 5;
/** A user ID a reputation document can have. Firestore refuses the others, and with them their whole batch. */
const isId = (value) => typeof value === 'string' && value !== '' && Buffer.byteLength(value) <= 128
  && !value.includes('/') && value !== '.' && value !== '..' && !/^__.*__$/s.test(value);
const average = (sum, count) => (count === 0 ? null : sum / count);

/**
 * Whether a rating counts.
 *
 * @param group  its group, `{ id, status, memberIds }`, or undefined if there isn't one
 * @param rating `{ id, groupId, data }`: the document's ID, the group it's stored under, and its fields
 */
function counts(group, rating) {
  const { id, groupId, data } = rating;
  if (!group || group.status !== 'COMPLETED' || !Array.isArray(group.memberIds) || !data) return false;

  // The document ID and the fields agree.
  const { raterUserId: rater, targetUserId: target } = data;
  if (!isId(rater) || !isId(target) || data.groupId !== groupId) return false;
  if (id !== `${groupId}_${rater}_${target}`) return false;

  // Two different people, both at the table.
  if (rater === target || !group.memberIds.includes(rater) || !group.memberIds.includes(target)) return false;

  // A no-show, or three scores. The old sliders' ratings have no noShow, and don't count.
  if (data.noShow === true) return true;
  return data.noShow === false && CATEGORIES.every((category) => isScore(data[category]));
}

/**
 * Everyone's numbers, from all the groups and ratings there are. Someone nobody has rated isn't in it.
 *
 * @param groups  `[{ id, status, memberIds }]`
 * @param ratings `[{ id, groupId, data }]`, where `groupId` is the group the rating is stored under
 * @returns `{ [userId]: { score, punctuality, friendliness, reliability, ratingCount, raterCount, dinnerCount,
 *   noShowCount } }`. Averages aren't rounded, and they're null for someone with no-shows only.
 */
function computeReputation(groups, ratings) {
  const groupsById = new Map(groups.map((group) => [group.id, group]));
  const totals = new Map();

  for (const rating of ratings) {
    if (!counts(groupsById.get(rating.groupId), rating)) continue;

    const { data, groupId } = rating;
    if (!totals.has(data.targetUserId)) {
      totals.set(data.targetUserId, {
        sums: { punctuality: 0, friendliness: 0, reliability: 0 },
        ratingCount: 0,
        raters: new Set(),
        dinners: new Set(),
        noShowCount: 0,
      });
    }
    const total = totals.get(data.targetUserId);
    if (data.noShow) {
      total.noShowCount += 1;
      continue;
    }
    for (const category of CATEGORIES) total.sums[category] += data[category];
    total.ratingCount += 1;
    total.raters.add(data.raterUserId);
    total.dinners.add(groupId);
  }

  const results = {};
  for (const [userId, { sums, ratingCount, raters, dinners, noShowCount }] of totals) {
    const punctuality = average(sums.punctuality, ratingCount);
    const friendliness = average(sums.friendliness, ratingCount);
    const reliability = average(sums.reliability, ratingCount);
    results[userId] = {
      score: ratingCount === 0 ? null : (punctuality + friendliness + reliability) / CATEGORIES.length,
      punctuality,
      friendliness,
      reliability,
      ratingCount,
      raterCount: raters.size,
      dinnerCount: dinners.size,
      noShowCount,
    };
  }
  return results;
}

module.exports = { computeReputation };
