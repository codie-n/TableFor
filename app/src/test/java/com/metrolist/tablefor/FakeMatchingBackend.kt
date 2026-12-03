package com.metrolist.tablefor

/** A member with this ID, named after it. */
fun member(id: String) = GroupMember(id, id.uppercase(), "Member", 5f, "None")

/** A free (or shared) time. */
fun slot(day: String, time: String, free: Boolean = true) = AvailabilityCell(0, day, time, free)
