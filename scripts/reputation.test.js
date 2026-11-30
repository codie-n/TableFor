const { test, describe } = require('node:test');
const assert = require('node:assert/strict');
const { computeReputation } = require('./reputation');

const finished = (id, ...memberIds) => ({ id, status: 'COMPLETED', memberIds });
const rating = (groupId, from, to, scores = [5, 4, 3], changes = {}) => ({
  id: `${groupId}_${from}_${to}`,
  groupId,
  data: {
    groupId, raterUserId: from, targetUserId: to, memberName: to, noShow: false,
    punctuality: scores[0], friendliness: scores[1], reliability: scores[2], notes: '', ...changes,
  },
});
const noShow = (groupId, from, to) =>
  rating(groupId, from, to, [null, null, null], { noShow: true });

const g = finished('g', 'a', 'b', 'c');

describe('ignored', () => {
  const ignored = (ratings, groups = [g]) => assert.deepEqual(computeReputation(groups, ratings), {});

  test('no ratings at all', () => ignored([]));

  for (const status of ['OPEN', 'FULL', 'SCHEDULED', 'CANCELLED', undefined]) {
    test(`a rating in a group that's ${status}`, () =>
      ignored([rating('g', 'a', 'b'), noShow('g', 'a', 'c')], [{ ...g, status }]));
  }

  test('a rating in a group that does not exist', () => ignored([rating('gone', 'a', 'b')]));

  test('a group without a list of members', () => {
    ignored([rating('g', 'a', 'b')], [{ id: 'g', status: 'COMPLETED' }]);
    ignored([rating('g', 'a', 'b')], [{ id: 'g', status: 'COMPLETED', memberIds: 'ab' }]);
  });

  test('a self-rating', () => ignored([rating('g', 'a', 'a'), noShow('g', 'b', 'b')]));

  test("a rater who isn't a member", () => ignored([rating('g', 'x', 'a'), noShow('g', 'x', 'a')]));

  test("a target who isn't a member", () => ignored([rating('g', 'a', 'x'), noShow('g', 'a', 'x')]));

  test('a document without noShow, such as an old slider rating', () => {
    const old = rating('g', 'a', 'b');
    delete old.data.noShow;
    ignored([old]);
  });

  for (const value of [null, 'false', 'true', 0, 1]) {
    test(`noShow: ${JSON.stringify(value)}`, () => ignored([rating('g', 'a', 'b', [5, 5, 5], { noShow: value })]));
  }

  for (const category of ['punctuality', 'friendliness', 'reliability']) {
    for (const value of [0, 6, -1, 4.5, '5', null, undefined, NaN]) {
      test(`${category}: ${value}`, () => ignored([rating('g', 'a', 'b', [5, 5, 5], { [category]: value })]));
    }
  }

  test("an ID that doesn't match its fields", () => {
    for (const id of ['g_a_c', 'g_b_a', 'h_a_b', 'a_b', 'g_a_b_2', 'auto-id']) {
      ignored([{ ...rating('g', 'a', 'b'), id }]);
    }
  });

  test('a groupId that differs from the group it is stored under', () => {
    ignored([rating('g', 'a', 'b', [5, 5, 5], { groupId: 'h' })], [g, finished('h', 'a', 'b')]);
    ignored([{ ...rating('h', 'a', 'b'), groupId: 'g' }], [g, finished('h', 'a', 'b')]);
  });

  test("people whose ID can't be a document ID, which would stop the script", () => {
    for (const id of ['__evil__', '____', '.', '..', 'a/b', 'x'.repeat(129)]) {
      ignored([rating('g', 'a', id), noShow('g', 'a', id)], [finished('g', 'a', id)]);
    }
  });

  test('missing or empty people, and no fields at all', () => {
    ignored([rating('g', '', 'b'), rating('g', 'a', '')], [finished('g', 'a', 'b', '')]);
    ignored([{ id: 'g_undefined_undefined', groupId: 'g', data: { groupId: 'g', noShow: true } }]);
    ignored([{ id: 'g_a_b', groupId: 'g', data: undefined }]);
  });

  test('and they leave the ones that count alone', () => {
    const results = computeReputation([g], [rating('g', 'a', 'b'), rating('g', 'x', 'b', [1, 1, 1])]);
    assert.deepEqual(Object.keys(results), ['b']);
    assert.equal(results.b.ratingCount, 1);
  });
});

describe('counted', () => {
  test('one rating', () => {
    assert.deepEqual(computeReputation([g], [rating('g', 'a', 'b', [5, 4, 3])]), {
      b: {
        score: 4, punctuality: 5, friendliness: 4, reliability: 3,
        ratingCount: 1, raterCount: 1, dinnerCount: 1, noShowCount: 0,
      },
    });
  });

  test('the category averages, and the score as the average of those, unrounded', () => {
    const { b } = computeReputation([g], [rating('g', 'a', 'b', [5, 4, 3]), rating('g', 'c', 'b', [4, 4, 4])]);
    assert.equal(b.punctuality, 4.5);
    assert.equal(b.friendliness, 4);
    assert.equal(b.reliability, 3.5);
    assert.equal(b.score, 4);

    const three = finished('h', 'a', 'b', 'c', 'd');
    const { b: uneven } = computeReputation([three], [
      rating('h', 'a', 'b', [5, 5, 5]), rating('h', 'c', 'b', [5, 5, 4]), rating('h', 'd', 'b', [4, 5, 5]),
    ]);
    assert.equal(uneven.punctuality, 14 / 3);
    assert.equal(uneven.score, (14 / 3 + 5 + 14 / 3) / 3);
  });

  test('different raters and dinners, not ratings', () => {
    const { b } = computeReputation([g, finished('h', 'a', 'b', 'd')], [
      rating('g', 'a', 'b'), rating('g', 'c', 'b'), rating('h', 'a', 'b'), rating('h', 'd', 'b'),
    ]);
    assert.equal(b.ratingCount, 4);
    assert.equal(b.raterCount, 3);
    assert.equal(b.dinnerCount, 2);
  });

  test('no-shows apart from scores', () => {
    const { b } = computeReputation([g, finished('h', 'a', 'b')], [
      rating('g', 'a', 'b', [5, 5, 5]), noShow('g', 'c', 'b'), noShow('h', 'a', 'b'),
    ]);
    assert.deepEqual(b, {
      score: 5, punctuality: 5, friendliness: 5, reliability: 5,
      ratingCount: 1, raterCount: 1, dinnerCount: 1, noShowCount: 2,
    });
  });

  test('someone with no-shows only has no score', () => {
    assert.deepEqual(computeReputation([g], [noShow('g', 'a', 'b')]), {
      b: {
        score: null, punctuality: null, friendliness: null, reliability: null,
        ratingCount: 0, raterCount: 0, dinnerCount: 0, noShowCount: 1,
      },
    });
  });

  test('everyone at the table, each with their own numbers', () => {
    const results = computeReputation([g], [
      rating('g', 'a', 'b', [1, 1, 1]), rating('g', 'b', 'a', [5, 5, 5]), noShow('g', 'a', 'c'),
    ]);
    assert.deepEqual(Object.keys(results).sort(), ['a', 'b', 'c']);
    assert.equal(results.a.score, 5);
    assert.equal(results.b.score, 1);
    assert.equal(results.c.noShowCount, 1);
  });

  test('without changing what it was given', () => {
    const ratings = [rating('g', 'a', 'b')];
    const before = structuredClone({ g, ratings });
    computeReputation([g], ratings);
    assert.deepEqual({ g, ratings }, before);
  });
});
