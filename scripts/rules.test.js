/**
 * Tests of firestore.rules, against the Firestore emulator (never the real project):
 *
 *   npx firebase-tools emulators:exec --project demo-tablefor --only firestore "node --test rules.test.js"
 *
 * Without the emulator, as in a plain `npm test`, they're skipped.
 */

const { test, describe, before, beforeEach, after } = require('node:test');
const fs = require('node:fs');
const path = require('node:path');

const emulator = process.env.FIRESTORE_EMULATOR_HOST;

describe('firestore.rules', { skip: emulator ? false : 'needs the Firestore emulator' }, () => {
  const { initializeTestEnvironment, assertSucceeds, assertFails } = require('@firebase/rules-unit-testing');
  const {
    doc, getDoc, getDocs, setDoc, updateDoc, deleteDoc, collection, collectionGroup, query, where,
    writeBatch, runTransaction, serverTimestamp, deleteField, Timestamp,
  } = require('firebase/firestore');

  let env;

  before(async () => {
    const [host, port] = emulator.split(':');
    env = await initializeTestEnvironment({
      projectId: 'demo-tablefor',
      firestore: {
        host,
        port: Number(port),
        rules: fs.readFileSync(path.join(__dirname, '..', 'firestore.rules'), 'utf8'),
      },
    });
  });
  beforeEach(() => env.clearFirestore());
  after(() => env?.cleanup());

  const as = (uid) => env.authenticatedContext(uid).firestore();
  const signedOut = () => env.unauthenticatedContext().firestore();

  /** Puts documents in place without any rules. */
  const seed = (documents) => env.withSecurityRulesDisabled(async (context) => {
    for (const [at, data] of Object.entries(documents)) await setDoc(doc(context.firestore(), at), data);
  });

  const slot = { dayIndex: 0, dayLabel: 'Mon, Nov 30', timeSlot: '7:00 PM', isAvailable: true };
  const member = (id) => ({ id, name: id.toUpperCase(), role: 'Member', rating: 5, diet: 'None' });
  const group = (memberIds, status = 'OPEN') => ({
    restaurantName: 'To be decided', cuisine: '', neighborhood: '', address: '', timeString: 'To be decided',
    status, memberIds, members: memberIds.map(member), sharedAvailability: [slot], createdAt: Timestamp.now(),
  });
  const finished = (memberIds, by = memberIds[0]) => ({
    ...group(memberIds, 'COMPLETED'), completedAt: Timestamp.now(), completedBy: by,
  });
  const finish = (uid) => ({ status: 'COMPLETED', completedAt: serverTimestamp(), completedBy: uid });
  const laterSlot = { ...slot, timeSlot: '8:00 PM' };
  /** What the app writes when `uid` joins a group of `ids`, with some of it changed. */
  const join = (uid, ids, changes = {}) => ({
    memberIds: [...ids, uid], members: [...ids, uid].map(member), status: ids.length >= 5 ? 'FULL' : 'OPEN',
    sharedAvailability: [slot], ...changes,
  });
  /** What the app writes when `uid` leaves a group of `ids`, with some of it changed. */
  const leave = (uid, ids, changes = {}) => {
    const rest = ids.filter((id) => id !== uid);
    return { memberIds: rest, members: rest.map(member), status: rest.length > 0 ? 'OPEN' : 'CANCELLED', ...changes };
  };
  const update = (uid, change) => updateDoc(doc(as(uid), 'dinner_groups/g'), change);

  const ratingPath = (from, to, groupId = 'g') => `dinner_groups/${groupId}/ratings/${groupId}_${from}_${to}`;
  const rating = (from, to, changes = {}) => ({
    groupId: 'g', raterUserId: from, targetUserId: to, memberName: to.toUpperCase(), noShow: false,
    punctuality: 5, friendliness: 4, reliability: 3, notes: '', submittedAt: serverTimestamp(), ...changes,
  });
  const noShow = (from, to, changes = {}) =>
    rating(from, to, { noShow: true, punctuality: null, friendliness: null, reliability: null, ...changes });
  const without = (data, field) => {
    const { [field]: _, ...rest } = data;
    return rest;
  };

  describe('matching still works', () => {
    test('anyone signed in can read and search groups; signed out, nobody can', async () => {
      await seed({ 'dinner_groups/g': group(['a']) });
      await assertSucceeds(getDoc(doc(as('x'), 'dinner_groups/g')));
      await assertSucceeds(getDocs(query(collection(as('x'), 'dinner_groups'), where('status', '==', 'OPEN'))));
      await assertSucceeds(
        getDocs(query(collection(as('a'), 'dinner_groups'), where('memberIds', 'array-contains', 'a'))));
      await assertFails(getDoc(doc(signedOut(), 'dinner_groups/g')));
    });

    test('create: an open group with yourself as its only member', async () => {
      await assertSucceeds(setDoc(doc(as('a'), 'dinner_groups/new'), group(['a'])));
    });

    for (const size of [1, 4, 5]) {
      test(`join: in a transaction, as member ${size + 1}`, async () => {
        const ids = ['a', 'b', 'c', 'd', 'e'].slice(0, size);
        await seed({ 'dinner_groups/g': group(ids) });
        const db = as('x');
        await assertSucceeds(runTransaction(db, async (transaction) => {
          const ref = doc(db, 'dinner_groups/g');
          const now = (await transaction.get(ref)).data();
          transaction.update(ref, {
            memberIds: [...now.memberIds, 'x'],
            members: [...now.members, member('x')],
            status: size === 5 ? 'FULL' : 'OPEN',
            sharedAvailability: [slot],
          });
        }));
      });
    }

    for (const status of ['OPEN', 'FULL']) {
      test(`leave: from a group that's ${status}, which reopens it`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b'], status) });
        const db = as('a');
        await assertSucceeds(runTransaction(db, async (transaction) => {
          const ref = doc(db, 'dinner_groups/g');
          await transaction.get(ref);
          transaction.update(ref, { members: [member('b')], memberIds: ['b'], status: 'OPEN' });
        }));
      });
    }

    test("leave: from a group that's SCHEDULED is refused", async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b'], 'SCHEDULED') });
      await assertFails(update('a', leave('a', ['a', 'b'])));
    });

    test('leave: as the last member, which cancels the group', async () => {
      await seed({ 'dinner_groups/g': group(['a']) });
      await assertSucceeds(
        updateDoc(doc(as('a'), 'dinner_groups/g'), { members: [], memberIds: [], status: 'CANCELLED' }));
    });

    test('signed out, nobody can create or update a group', async () => {
      await seed({ 'dinner_groups/g': group(['a']) });
      await assertFails(setDoc(doc(signedOut(), 'dinner_groups/new'), group(['a'])));
      await assertFails(updateDoc(doc(signedOut(), 'dinner_groups/g'), join('x', ['a'])));
      await assertFails(updateDoc(doc(signedOut(), 'dinner_groups/g'), leave('a', ['a'])));
    });

    test('nobody can delete a group', async () => {
      await seed({ 'dinner_groups/g': group(['a']), 'dinner_groups/done': finished(['a', 'b']) });
      await assertFails(deleteDoc(doc(as('a'), 'dinner_groups/g')));
      await assertFails(deleteDoc(doc(as('a'), 'dinner_groups/done')));
    });
  });

  describe('a new group', () => {
    const create = (data) => setDoc(doc(as('a'), 'dinner_groups/new'), data);

    for (const status of ['FULL', 'SCHEDULED', 'COMPLETED', 'CANCELLED', '']) {
      test(`can't start as "${status}"`, () => assertFails(create(group(['a'], status))));
    }

    test("can't start finished, even with everything a finish sets", () =>
      assertFails(create({ ...group(['a']), ...finish('a') })));

    test('has to have a status', () => assertFails(create(without(group(['a']), 'status'))));

    test('has to list its creator, and nobody else', async () => {
      for (const memberIds of [['b'], [], ['a', 'b'], ['b', 'a'], ['a', 'a'], { a: true }, 'a', null]) {
        await assertFails(create({ ...group(['a']), memberIds }));
      }
      await assertFails(create(without(group(['a']), 'memberIds')));
      await assertFails(create(group(['a', 'b'])));
    });

    test('has to have one member entry, for its creator', async () => {
      const entries = [[], [member('b')], [member('a'), member('b')], [member('b'), member('a')], ['a'], 'a', null];
      for (const members of entries) await assertFails(create({ ...group(['a']), members }));
      await assertFails(create({ ...group(['a']), members: { 0: member('a') } }));
      await assertFails(create(without(group(['a']), 'members')));
    });

    test('has to have 1 to 100 shared times', async () => {
      const times = (count) => Array.from({ length: count }, (_, i) => ({ ...slot, timeSlot: `Time ${i}` }));
      for (const count of [1, 77, 100]) {
        const at = doc(as('a'), `dinner_groups/new${count}`);
        await assertSucceeds(setDoc(at, { ...group(['a']), sharedAvailability: times(count) }));
      }
      for (const sharedAvailability of [[], times(101), { 0: slot }, 'any', null]) {
        await assertFails(create({ ...group(['a']), sharedAvailability }));
      }
      await assertFails(create(without(group(['a']), 'sharedAvailability')));
    });
  });

  describe('joining a group', () => {
    const open = (changes = {}) => seed({ 'dinner_groups/g': { ...group(['a', 'b']), ...changes } });

    test('keeps the shared times, or narrows them', async () => {
      const both = { sharedAvailability: [slot, laterSlot] };
      await open(both);
      await assertSucceeds(update('x', join('x', ['a', 'b'], both)));
      await assertSucceeds(update('y', join('y', ['a', 'b', 'x'], { sharedAvailability: [laterSlot] })));
    });

    test("can't empty, widen or change the shared times", async () => {
      await open();
      for (const sharedAvailability of [
        [], [slot, laterSlot], [laterSlot], [{ ...slot, isAvailable: false }], { 0: slot }, 'any', null, deleteField(),
      ]) {
        await assertFails(update('x', join('x', ['a', 'b'], { sharedAvailability })));
      }
    });

    test('adds the caller, and nobody else', async () => {
      await open();
      for (const memberIds of [
        ['a', 'b'], ['a', 'b', 'y'], ['a', 'b', 'x', 'y'], ['a', 'x'], ['a', 'x', 'y'], ['a', 'x', 'x'], ['x'],
        'abx', null, deleteField(),
      ]) {
        const ids = Array.isArray(memberIds) ? memberIds : ['a', 'b', 'x'];
        await assertFails(update('x', join('x', ['a', 'b'], { memberIds, members: ids.map(member) })));
      }
    });

    test('has a member entry for each ID', async () => {
      await open();
      for (const ids of [['a', 'b'], ['a', 'b', 'x', 'y'], []]) {
        await assertFails(update('x', join('x', ['a', 'b'], { members: ids.map(member) })));
      }
      await assertFails(update('x', join('x', ['a', 'b'], { members: deleteField() })));
    });

    test("isn't for someone already in it", async () => {
      await open();
      await assertFails(update('a', join('a', ['a', 'b'])));
    });

    for (const status of ['FULL', 'SCHEDULED', 'CANCELLED', 'COMPLETED', '']) {
      test(`is refused when it's "${status}"`, async () => {
        await open({ status });
        await assertFails(update('x', join('x', ['a', 'b'])));
      });
    }

    test('is refused when it has no status', async () => {
      await seed({ 'dinner_groups/g': without(group(['a', 'b']), 'status') });
      await assertFails(update('x', join('x', ['a', 'b'])));
    });

    test('is refused when it has six members, even if it says OPEN', async () => {
      const six = ['a', 'b', 'c', 'd', 'e', 'f'];
      await seed({ 'dinner_groups/g': group(six) });
      for (const status of ['OPEN', 'FULL']) await assertFails(update('x', join('x', six, { status })));
    });

    test('makes it FULL as the sixth member, and only then', async () => {
      const five = ['a', 'b', 'c', 'd', 'e'];
      await open();
      for (const status of ['FULL', 'SCHEDULED', 'CANCELLED', 'COMPLETED', '', deleteField()]) {
        await assertFails(update('x', join('x', ['a', 'b'], { status })));
      }
      await seed({ 'dinner_groups/g': group(five) });
      for (const status of ['OPEN', 'SCHEDULED', 'CANCELLED', 'COMPLETED', deleteField()]) {
        await assertFails(update('x', join('x', five, { status })));
      }
      await assertSucceeds(update('x', join('x', five)));
    });

    for (const [field, value] of Object.entries({
      restaurantName: 'Elsewhere', timeString: 'Tonight', cuisine: 'Thai', address: '1 Road',
      createdAt: Timestamp.fromMillis(0), completedBy: 'x', extra: 1,
    })) {
      test(`can't change ${field} too`, async () => {
        await open();
        await assertFails(update('x', join('x', ['a', 'b'], { [field]: value })));
      });
    }
  });

  describe('leaving a group', () => {
    const three = ['a', 'b', 'c'];
    const open = (changes = {}) => seed({ 'dinner_groups/g': { ...group(three), ...changes } });

    for (const who of three) {
      test(`removes the caller, as member ${three.indexOf(who) + 1} of 3`, async () => {
        await open();
        await assertSucceeds(update(who, leave(who, three)));
      });
    }

    test('reopens a full group of six', async () => {
      const six = [...three, 'd', 'e', 'f'];
      await seed({ 'dinner_groups/g': group(six, 'FULL') });
      await assertSucceeds(update('d', leave('d', six)));
    });

    test('removes nobody else', async () => {
      await open();
      for (const ids of [['a', 'c'], ['a', 'b'], ['b'], ['c'], [], ['b', 'c', 'x'], ['x', 'b'], ['c', 'b'], three]) {
        const status = ids.length > 0 ? 'OPEN' : 'CANCELLED';
        await assertFails(update('a', { memberIds: ids, members: ids.map(member), status }));
      }
      await assertFails(update('a', leave('a', three, { memberIds: deleteField() })));
    });

    test("isn't for someone who isn't in it", async () => {
      await open();
      await assertFails(update('x', leave('a', three)));
      await open({ status: 'FULL' });
      await assertFails(update('x', leave('x', three)));
      await assertFails(update('x', { status: 'OPEN' }));
    });

    test("keeps as many member entries as IDs, and doesn't change one", async () => {
      await open();
      for (const members of [
        [], [member('b')], three.map(member), [member('b'), { ...member('c'), name: 'Changed' }],
        [member('b'), member('x')], 'bc', null, deleteField(),
      ]) {
        await assertFails(update('a', leave('a', three, { members })));
      }
    });

    test('reopens it, or cancels it when nobody is left', async () => {
      await open();
      for (const status of ['FULL', 'SCHEDULED', 'CANCELLED', 'COMPLETED', '', deleteField()]) {
        await assertFails(update('a', leave('a', three, { status })));
      }
      await seed({ 'dinner_groups/g': group(['a']) });
      for (const status of ['OPEN', 'FULL', 'SCHEDULED', 'COMPLETED', deleteField()]) {
        await assertFails(update('a', leave('a', ['a'], { status })));
      }
    });

    for (const status of ['SCHEDULED', 'CANCELLED', 'COMPLETED', '']) {
      test(`is refused when it's "${status}"`, async () => {
        await open({ status });
        await assertFails(update('a', leave('a', three)));
      });
    }

    test('is refused when it has no status', async () => {
      await seed({ 'dinner_groups/g': without(group(three), 'status') });
      await assertFails(update('a', leave('a', three)));
    });

    for (const [field, value] of Object.entries({
      restaurantName: 'Elsewhere', timeString: 'Tonight', sharedAvailability: [laterSlot],
      createdAt: Timestamp.fromMillis(0), extra: 1,
    })) {
      test(`can't change ${field} too`, async () => {
        await open();
        await assertFails(update('a', leave('a', three, { [field]: value })));
      });
    }
  });

  describe('an open group', () => {
    for (const [who, uid] of [['a member', 'a'], ["someone who isn't in it", 'x']]) {
      test(`can't have someone else added or removed by ${who}`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b']) });
        await assertFails(update(uid, join('y', ['a', 'b'])));
        await assertFails(update(uid, leave('b', ['a', 'b'])));
        await assertFails(update(uid, { memberIds: ['a', 'b', 'y'] }));
        await assertFails(update(uid, { memberIds: ['a'] }));
        await assertFails(update(uid, { memberIds: [], members: [], status: 'CANCELLED' }));
      });

      for (const [field, value] of Object.entries({
        restaurantName: 'Elsewhere', cuisine: 'Thai', neighborhood: 'Here', address: '1 Road', timeString: 'Tonight',
        members: [{ ...member('a'), name: 'Changed' }, member('b')], sharedAvailability: [laterSlot],
        createdAt: Timestamp.fromMillis(0), completedBy: 'a', extra: 1,
      })) {
        test(`can't have its ${field} changed by ${who}`, async () => {
          await seed({ 'dinner_groups/g': group(['a', 'b']) });
          await assertFails(update(uid, { [field]: value }));
        });
      }

      for (const status of ['FULL', 'SCHEDULED', 'CANCELLED', 'COMPLETED', '']) {
        test(`can't be made "${status}" by ${who}`, async () => {
          await seed({ 'dinner_groups/g': group(['a', 'b']) });
          await assertFails(update(uid, { status }));
        });
      }

      test(`can't be replaced by ${who}`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b']) });
        await assertFails(setDoc(doc(as(uid), 'dinner_groups/g'), group([uid])));
      });
    }
  });

  describe('staging a dinner with a stranger (O5)', () => {
    test("is refused, whether they're in the group from the start or added later", async () => {
      await assertFails(setDoc(doc(as('a'), 'dinner_groups/g'), group(['a', 'x'])));
      await assertFails(setDoc(doc(as('a'), 'dinner_groups/g'), { ...group(['a']), memberIds: ['a', 'x'] }));
      await assertSucceeds(setDoc(doc(as('a'), 'dinner_groups/g'), group(['a'])));
      await assertFails(update('a', join('x', ['a'])));
      await assertFails(update('a', { memberIds: ['a', 'x'] }));
      await assertFails(update('a', { ...finish('a'), memberIds: ['a', 'x'] }));
      await assertFails(update('a', finish('a')));
      await assertFails(setDoc(doc(as('a'), ratingPath('a', 'x')), rating('a', 'x')));
    });

    test('works for a dinner they joined themselves', async () => {
      await assertSucceeds(setDoc(doc(as('a'), 'dinner_groups/g'), group(['a'])));
      await assertSucceeds(update('b', join('b', ['a'])));
      await assertSucceeds(update('a', finish('a')));
      await assertSucceeds(setDoc(doc(as('a'), ratingPath('a', 'b')), rating('a', 'b')));
    });
  });

  describe('finishing a dinner', () => {
    for (const status of ['OPEN', 'FULL', 'SCHEDULED']) {
      test(`a member can finish a group of two that's ${status}`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b'], status) });
        const db = as('b');
        await assertSucceeds(runTransaction(db, async (transaction) => {
          const ref = doc(db, 'dinner_groups/g');
          await transaction.get(ref);
          transaction.update(ref, finish('b'));
        }));
      });
    }

    for (const status of ['CANCELLED', 'COMPLETED', '', 'DONE', null]) {
      test(`a group whose status is ${JSON.stringify(status)} can't be finished (O8)`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b'], status) });
        await assertFails(update('a', finish('a')));
      });
    }

    test("a group with no status can't be finished (O8)", async () => {
      await seed({ 'dinner_groups/g': without(group(['a', 'b']), 'status') });
      await assertFails(update('a', finish('a')));
    });

    test('has to make it COMPLETED', async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      for (const status of ['OPEN', 'FULL', 'SCHEDULED', 'CANCELLED', '', deleteField()]) {
        await assertFails(update('a', { ...finish('a'), status }));
      }
      await assertFails(update('a', without(finish('a'), 'status')));
    });

    test("someone who isn't a member can't", async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      await assertFails(updateDoc(doc(as('x'), 'dinner_groups/g'), finish('x')));
      await assertFails(updateDoc(doc(signedOut(), 'dinner_groups/g'), finish('a')));
    });

    test("nobody can join and finish in one write", async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      await assertFails(updateDoc(doc(as('x'), 'dinner_groups/g'), { ...finish('x'), memberIds: ['a', 'b', 'x'] }));
      await assertFails(update('x', { ...join('x', ['a', 'b']), ...finish('x') }));
    });

    test("a group of one can't be finished, nor one listing the same member twice", async () => {
      await seed({ 'dinner_groups/g': group(['a']), 'dinner_groups/twice': group(['a', 'a']) });
      await assertFails(updateDoc(doc(as('a'), 'dinner_groups/g'), finish('a')));
      await assertFails(updateDoc(doc(as('a'), 'dinner_groups/twice'), finish('a')));
    });

    test('completedBy has to be the caller', async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      await assertFails(updateDoc(doc(as('a'), 'dinner_groups/g'), finish('b')));
      await assertFails(updateDoc(doc(as('a'), 'dinner_groups/g'), without(finish('a'), 'completedBy')));
    });

    test("completedAt has to be the server's time", async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      const at = doc(as('a'), 'dinner_groups/g');
      await assertFails(updateDoc(at, { ...finish('a'), completedAt: Timestamp.fromMillis(0) }));
      await assertFails(updateDoc(at, { ...finish('a'), completedAt: 'now' }));
      await assertFails(updateDoc(at, without(finish('a'), 'completedAt')));
    });

    for (const [field, value] of Object.entries({
      memberIds: ['a'], members: [], restaurantName: 'Elsewhere', sharedAvailability: [], extra: 1,
    })) {
      test(`can't change ${field} too`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b']) });
        await assertFails(updateDoc(doc(as('a'), 'dinner_groups/g'), { ...finish('a'), [field]: value }));
      });
    }

    test("a set() that drops the other fields can't finish one", async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      await assertFails(setDoc(doc(as('a'), 'dinner_groups/g'), { ...finish('a'), memberIds: ['a', 'b'] }));
    });
  });

  for (const [status, data] of [['COMPLETED', finished(['a', 'b'])], ['CANCELLED', group(['a', 'b'], 'CANCELLED')]]) {
    describe(`a ${status} group`, () => {
      for (const [what, uid, change] of [
        ['reopened', 'a', { status: 'OPEN' }],
        ['left', 'a', leave('a', ['a', 'b'])],
        ['joined', 'x', join('x', ['a', 'b'])],
        ['renamed', 'a', { restaurantName: 'Elsewhere' }],
        ['finished again', 'a', finish('a')],
        ['given a new field', 'a', { extra: 1 }],
      ]) {
        test(`can't be ${what}`, async () => {
          await seed({ 'dinner_groups/g': data });
          await assertFails(update(uid, change));
        });
      }

      test("can't be replaced", async () => {
        await seed({ 'dinner_groups/g': data });
        await assertFails(setDoc(doc(as('a'), 'dinner_groups/g'), group(['a'])));
      });
    });
  }

  test('a group everyone has left stays empty', async () => {
    await seed({ 'dinner_groups/g': group([], 'CANCELLED') });
    await assertFails(update('a', join('a', [])));
    await assertFails(update('a', { status: 'OPEN' }));
  });

  describe('a rating', () => {
    const dinner = (memberIds = ['a', 'b', 'c']) => seed({ 'dinner_groups/g': finished(memberIds) });
    const write = (uid, data, at = ratingPath(data.raterUserId, data.targetUserId)) => setDoc(doc(as(uid), at), data);

    test('one member of a finished dinner can rate another', async () => {
      await dinner();
      await assertSucceeds(write('a', rating('a', 'b')));
      await assertSucceeds(write('b', rating('b', 'a', { notes: 'Great company' })));
      await assertSucceeds(write('a', noShow('a', 'c')));
    });

    test('a whole dinner of six in one batch', async () => {
      await dinner(['a', 'b', 'c', 'd', 'e', 'f']);
      const db = as('a');
      const batch = writeBatch(db);
      for (const to of ['b', 'c', 'd', 'e', 'f']) batch.set(doc(db, ratingPath('a', to)), rating('a', to));
      await assertSucceeds(batch.commit());
    });

    test('one bad rating refuses its whole batch', async () => {
      await dinner();
      const db = as('a');
      const batch = writeBatch(db);
      batch.set(doc(db, ratingPath('a', 'b')), rating('a', 'b'));
      batch.set(doc(db, ratingPath('a', 'c')), rating('a', 'c', { punctuality: 6 }));
      await assertFails(batch.commit());
    });

    test('can be changed by the person who wrote it, also into a no-show', async () => {
      await dinner();
      await assertSucceeds(write('a', rating('a', 'b')));
      await assertSucceeds(write('a', rating('a', 'b', { punctuality: 1 })));
      await assertSucceeds(write('a', noShow('a', 'b')));
    });

    test('replaces an old slider rating', async () => {
      await dinner();
      const { noShow: _, ...old } = { ...rating('a', 'b'), submittedAt: Timestamp.now() };
      await seed({ [ratingPath('a', 'b')]: old });
      await assertSucceeds(write('a', rating('a', 'b')));
    });

    for (const status of ['OPEN', 'FULL', 'SCHEDULED', 'CANCELLED']) {
      test(`is refused while the group is ${status}`, async () => {
        await seed({ 'dinner_groups/g': group(['a', 'b'], status) });
        await assertFails(write('a', rating('a', 'b')));
      });
    }

    test('is refused for a group that does not exist', () => assertFails(write('a', rating('a', 'b'))));

    test('is refused in the same batch as the finish', async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      const db = as('a');
      const batch = writeBatch(db);
      batch.update(doc(db, 'dinner_groups/g'), finish('a'));
      batch.set(doc(db, ratingPath('a', 'b')), rating('a', 'b'));
      await assertFails(batch.commit());
    });

    test('is refused from someone who was not at the table, or signed out', async () => {
      await dinner();
      await assertFails(write('x', rating('x', 'b')));
      await assertFails(setDoc(doc(signedOut(), ratingPath('a', 'b')), rating('a', 'b')));
    });

    test('is refused about yourself, or someone who was not at the table', async () => {
      await dinner();
      await assertFails(write('a', rating('a', 'a')));
      await assertFails(write('a', rating('a', 'x')));
    });

    test("is refused in someone else's name", async () => {
      await dinner();
      await assertFails(write('a', rating('b', 'c')));
      await assertFails(write('a', rating('b', 'c'), ratingPath('a', 'c')));
    });

    test('is refused under an ID that does not match its fields', async () => {
      await dinner();
      for (const id of ['g_a_c', 'g_b_a', 'x_a_b', 'g_a_b_2', 'a_b', 'anything']) {
        await assertFails(write('a', rating('a', 'b'), `dinner_groups/g/ratings/${id}`));
      }
    });

    test('is refused with another group in its fields', async () => {
      await dinner();
      await seed({ 'dinner_groups/h': finished(['a', 'b']) });
      await assertFails(write('a', rating('a', 'b', { groupId: 'h' })));
      await assertFails(write('a', rating('a', 'b', { groupId: 'h' }), 'dinner_groups/g/ratings/h_a_b'));
    });

    for (const score of ['punctuality', 'friendliness', 'reliability']) {
      test(`needs a whole ${score} from 1 to 5`, async () => {
        await dinner();
        for (const value of [0, 6, -1, 4.5, '5', null, true, [5]]) {
          await assertFails(write('a', rating('a', 'b', { [score]: value })));
        }
        await assertFails(write('a', without(rating('a', 'b'), score)));
        await assertSucceeds(write('a', rating('a', 'b', { [score]: 1 })));
        await assertSucceeds(write('a', rating('a', 'b', { [score]: 5 })));
      });

      test(`that's a no-show needs a null ${score}`, async () => {
        await dinner();
        await assertFails(write('a', noShow('a', 'b', { [score]: 5 })));
        await assertFails(write('a', without(noShow('a', 'b'), score)));
      });
    }

    test('needs noShow to be true or false', async () => {
      await dinner();
      for (const value of [null, 'false', 0, 1]) await assertFails(write('a', rating('a', 'b', { noShow: value })));
      await assertFails(write('a', without(rating('a', 'b'), 'noShow')));
      await assertFails(write('a', rating('a', 'b', { noShow: true })));
      await assertFails(write('a', noShow('a', 'b', { noShow: false })));
    });

    test('takes a note of at most 500 characters', async () => {
      await dinner();
      await assertSucceeds(write('a', rating('a', 'b', { notes: 'x'.repeat(500) })));
      await assertFails(write('a', rating('a', 'b', { notes: 'x'.repeat(501) })));
      for (const value of [null, 5, ['x']]) await assertFails(write('a', rating('a', 'b', { notes: value })));
      await assertFails(write('a', without(rating('a', 'b'), 'notes')));
    });

    test('counts an emoji in a note as the app does, or more generously', async () => {
      await dinner();
      await assertSucceeds(write('a', rating('a', 'b', { notes: '\u{1F35C}'.repeat(250) })));
    });

    test("needs a short name and the server's time", async () => {
      await dinner();
      await assertSucceeds(write('a', rating('a', 'b', { memberName: 'n'.repeat(100) })));
      await assertFails(write('a', rating('a', 'b', { memberName: 'n'.repeat(101) })));
      for (const value of [null, 5, ['x']]) await assertFails(write('a', rating('a', 'b', { memberName: value })));
      await assertFails(write('a', without(rating('a', 'b'), 'memberName')));
      await assertFails(write('a', rating('a', 'b', { submittedAt: Timestamp.fromMillis(0) })));
      await assertFails(write('a', without(rating('a', 'b'), 'submittedAt')));
    });

    test('takes no other fields', async () => {
      await dinner();
      await assertFails(write('a', rating('a', 'b', { ratingId: 'g_a_b' })));
      await assertFails(write('a', rating('a', 'b', { score: 5 })));
    });

    test('can be read only by the person who wrote it', async () => {
      await dinner();
      await seed({ [ratingPath('a', 'b')]: { ...rating('a', 'b'), submittedAt: Timestamp.now() } });
      await assertSucceeds(getDoc(doc(as('a'), ratingPath('a', 'b'))));
      await assertFails(getDoc(doc(as('b'), ratingPath('a', 'b'))));
      await assertFails(getDoc(doc(as('c'), ratingPath('a', 'b'))));
      await assertFails(getDoc(doc(signedOut(), ratingPath('a', 'b'))));
    });

    test("can be listed only with a query for your own", async () => {
      await dinner();
      await seed({ [ratingPath('a', 'b')]: { ...rating('a', 'b'), submittedAt: Timestamp.now() } });
      const ratings = (uid) => collection(as(uid), 'dinner_groups/g/ratings');
      await assertSucceeds(getDocs(query(ratings('a'), where('raterUserId', '==', 'a'))));
      await assertSucceeds(getDocs(query(ratings('b'), where('raterUserId', '==', 'b'))));
      await assertFails(getDocs(ratings('a')));
      await assertFails(getDocs(query(ratings('b'), where('raterUserId', '==', 'a'))));
      await assertFails(getDocs(query(ratings('b'), where('targetUserId', '==', 'b'))));
      await assertFails(getDocs(query(collectionGroup(as('a'), 'ratings'), where('raterUserId', '==', 'a'))));
    });

    test("can't be deleted, or taken over by its target", async () => {
      await dinner();
      await seed({ [ratingPath('a', 'b')]: { ...rating('a', 'b'), submittedAt: Timestamp.now() } });
      await assertFails(deleteDoc(doc(as('a'), ratingPath('a', 'b'))));
      await assertFails(updateDoc(doc(as('b'), ratingPath('a', 'b')), { punctuality: 5 }));
    });
  });

  describe('reputation', () => {
    const numbers = { score: 4.5, raterCount: 3 };

    test('anyone signed in can read it; signed out, nobody can', async () => {
      await seed({ 'reputation/a': numbers });
      await assertSucceeds(getDoc(doc(as('b'), 'reputation/a')));
      await assertSucceeds(getDoc(doc(as('b'), 'reputation/nobody')));
      await assertFails(getDoc(doc(signedOut(), 'reputation/a')));
    });

    test('nobody can write it, least of all their own', async () => {
      await seed({ 'reputation/a': numbers });
      for (const uid of ['a', 'b']) {
        await assertFails(setDoc(doc(as(uid), 'reputation/a'), numbers));
        await assertFails(updateDoc(doc(as(uid), 'reputation/a'), { score: 5 }));
        await assertFails(deleteDoc(doc(as(uid), 'reputation/a')));
      }
      await assertFails(setDoc(doc(as('b'), 'reputation/b'), numbers));
    });
  });

  describe('what this leaves as it was', () => {
    const profile = { name: 'A', bio: '', location: '', diets: [], cuisinePreferences: [], budget: '', trustRating: 5, totalRatings: 0 };

    test('profiles: you write yours, whole, and read everyone\'s', async () => {
      await assertSucceeds(setDoc(doc(as('a'), 'users/a'), profile));
      await assertSucceeds(getDoc(doc(as('b'), 'users/a')));
      await assertFails(setDoc(doc(as('b'), 'users/a'), profile));
    });

    test('schedules: you write yours, and read everyone\'s', async () => {
      await assertSucceeds(setDoc(doc(as('a'), 'schedules/a'), { cells: [slot] }));
      await assertSucceeds(getDoc(doc(as('b'), 'schedules/a')));
      await assertFails(setDoc(doc(as('b'), 'schedules/a'), { cells: [] }));
    });

    test('messages: members only, and never updated', async () => {
      await seed({ 'dinner_groups/g': group(['a', 'b']) });
      const at = 'dinner_groups/g/messages/m';
      const message = { senderId: 'a', senderName: 'A', text: 'Hi', timestamp: '6:45 PM', read: false };
      await assertSucceeds(setDoc(doc(as('a'), at), message));
      await assertSucceeds(getDoc(doc(as('b'), at)));
      await assertFails(getDoc(doc(as('x'), at)));
      await assertFails(setDoc(doc(as('x'), 'dinner_groups/g/messages/n'), { ...message, senderId: 'x' }));
      await assertFails(updateDoc(doc(as('b'), at), { read: true }));
    });

    test('anything else is refused', async () => {
      await assertFails(setDoc(doc(as('a'), 'ratings/g_a_b'), rating('a', 'b')));
      await assertFails(getDoc(doc(as('a'), 'anything/else')));
    });
  });
});
