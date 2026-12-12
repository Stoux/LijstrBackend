package nl.lijstr.platform.db

import org.jooq.Condition
import org.jooq.Field
import org.jooq.impl.DSL

/**
 * Case-insensitive match on a citext column. jOOQ binds Strings as varchar, which makes Postgres
 * compare as text (case-sensitive), so the value is cast to citext explicitly.
 */
fun Field<String?>.eqCitext(value: String): Condition =
    DSL.condition("{0} = cast({1} as citext)", this, DSL.`val`(value))
