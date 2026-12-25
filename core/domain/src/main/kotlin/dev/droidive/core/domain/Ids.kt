package dev.droidive.core.domain

import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class SessionId(val value: String)

@Serializable
@JvmInline
value class ConnectionId(val value: String)

@Serializable
@JvmInline
value class DelegationId(val value: String)

@Serializable
@JvmInline
value class TaskId(val value: String)

@Serializable
@JvmInline
value class ActionId(val value: String)

@Serializable
@JvmInline
value class SnapshotId(val value: String)

@Serializable
@JvmInline
value class TurnId(val value: String)

@Serializable
@JvmInline
value class MemoryId(val value: String)

@Serializable
@JvmInline
value class ApprovalId(val value: String)

data class TaskRevision(val value: Long) : Comparable<TaskRevision> {
    init {
        require(value >= 0) { "Task revision must not be negative." }
    }

    override fun compareTo(other: TaskRevision): Int = value.compareTo(other.value)

    fun next(): TaskRevision = TaskRevision(value + 1)
}
