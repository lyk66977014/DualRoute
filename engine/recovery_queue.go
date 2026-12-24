package main

import (
	"context"
	"time"
)

// One shared timer and a bounded number of active workers even for large groups.
type scheduledRecovery struct {
	ctx      context.Context
	key      PathHealthKey
	entry    *healthEntry
	ob       Outbound
	provider func(NetKind) (PhysicalDialer, bool)
	step     int
	due      time.Time
}

func (m *PathHealthMonitor) scheduleLocked(job *scheduledRecovery) {
	if m.pending == nil {
		m.pending = make(map[PathHealthKey]*scheduledRecovery)
	}
	job.due = time.Now().Add(time.Duration(m.backoffSteps[job.step]) * time.Second)
	if job.step < len(m.backoffSteps)-1 {
		job.step++
	}
	m.pending[job.key] = job
	if m.timer == nil || job.due.Before(m.wakeup) {
		m.armLocked(job.due)
	}
}

func (m *PathHealthMonitor) armLocked(due time.Time) {
	if m.timer != nil {
		m.timer.Stop()
		m.timer = nil
	}
	m.wakeup = due
	if due.IsZero() || m.busy >= maxProxyProbeConcurrency {
		return
	}
	m.timer = time.AfterFunc(time.Until(due), func() {
		m.mu.Lock()
		defer m.mu.Unlock()
		m.dispatchLocked()
	})
}

func (m *PathHealthMonitor) dispatchLocked() {
	for m.busy < maxProxyProbeConcurrency {
		var next *scheduledRecovery
		for k, j := range m.pending {
			if j.ctx.Err() != nil || m.entries[k] != j.entry {
				delete(m.pending, k)
				continue
			}
			if next == nil || j.due.Before(next.due) {
				next = j
			}
		}
		if next == nil {
			m.armLocked(time.Time{})
			return
		}
		if time.Until(next.due) > 0 {
			m.armLocked(next.due)
			return
		}
		delete(m.pending, next.key)
		m.busy++
		go m.runScheduled(next)
	}
	m.armLocked(time.Time{})
}

func (m *PathHealthMonitor) runScheduled(j *scheduledRecovery) {
	retry := m.recoveryAttempt(j.ctx, j.key, j.ob, j.provider, j.entry)
	m.mu.Lock()
	defer m.mu.Unlock()
	m.busy--
	if retry && j.ctx.Err() == nil && m.entries[j.key] == j.entry {
		m.scheduleLocked(j)
	}
	m.dispatchLocked()
}
