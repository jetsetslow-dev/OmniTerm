package com.jetsetslow.omniterm.ui

import com.jetsetslow.omniterm.data.AnsibleTask

/** States the visual task form accepts (anything else only fails remotely, after the run). */
val SERVICE_STATES = setOf("started", "stopped", "restarted", "reloaded")
val PACKAGE_STATES = setOf("present", "absent", "latest")

/** One field of a visual task that cannot be saved as it stands. */
enum class TaskProblem { NAME, DUPLICATE_NAME, COMMAND, DEST, CONTENT, FIRST, STATE }

/**
 * Every reason one visual task cannot be saved, in field order: the single source the
 * dialog's problem count and the row's field errors both read. FIRST is the service or
 * package name field; STATE is an out-of-list state a parsed task can still carry.
 */
private fun ansibleTaskProblems(task: AnsibleTask): List<TaskProblem> = buildList {
    if (task.name.isBlank()) add(TaskProblem.NAME)
    when (task) {
        is AnsibleTask.Shell -> if (task.command.isBlank()) add(TaskProblem.COMMAND)
        is AnsibleTask.Copy -> {
            if (task.dest.isBlank()) add(TaskProblem.DEST)
            if (task.content.isBlank()) add(TaskProblem.CONTENT)
        }
        is AnsibleTask.ServiceTask -> {
            if (task.service.isBlank()) add(TaskProblem.FIRST)
            if (task.state.lowercase() !in SERVICE_STATES) add(TaskProblem.STATE)
        }
        is AnsibleTask.PackageTask -> {
            if (task.pkg.isBlank()) add(TaskProblem.FIRST)
            if (task.state.lowercase() !in PACKAGE_STATES) add(TaskProblem.STATE)
        }
    }
}

/**
 * [ansibleTaskProblems] for a whole playbook, in task order: a later task reusing an earlier
 * task's (trimmed) name also gets [TaskProblem.DUPLICATE_NAME] on its name field, so the dialog's
 * problem count — the sum of these lists — counts it. Blank names are not duplicates of each
 * other; each already carries its own NAME problem.
 */
fun ansibleTasksProblems(tasks: List<AnsibleTask>): List<List<TaskProblem>> {
    val seen = mutableSetOf<String>()
    return tasks.map { task ->
        val problems = ansibleTaskProblems(task).toMutableList()
        val trimmed = task.name.trim()
        if (trimmed.isNotEmpty() && !seen.add(trimmed)) problems.add(0, TaskProblem.DUPLICATE_NAME)
        problems
    }
}
