package main

import (
	"context"
	"encoding/json"
	"testing"
)

func TestDiagParts(t *testing.T) {
	sessionTest(t)
	read := func() diagReport {
		var r diagReport
		if err := json.Unmarshal([]byte(diagCommand(5)), &r); err != nil {
			t.Fatal(err)
		}
		return r
	}
	for i := 0; i < 10; i++ {
		for j := 0; j < 1000; j++ {
			diagMark("sample")
		}
		r := read()
		if len(r.Events) != 1000 || r.Lost != 0 || r.From != i*1001+1 || read().Through != r.Through {
			t.Fatal(i)
		}
		for j, e := range r.Events {
			if e.Seq != r.From+j {
				t.Fatal(j)
			}
		}
		diagMark("during_write")
		diagCommand(6)
		if tail := read(); len(tail.Events) != 1 || tail.From != r.Through+1 {
			t.Fatal(i)
		}
		diagCommand(6)
	}
	for j := 0; j < diagLimit+3; j++ {
		diagMark("overflow")
	}
	diagCommand(2)
	if r := read(); r.Lost != 3 || r.Running {
		t.Fatal(r.Lost)
	}
	diagCommand(6)
	if r := read(); r.Lost != 3 || len(r.Events) != 0 {
		t.Fatal(r.Lost)
	}
}
func TestDiagParentDetached(t *testing.T) {
	f := &diagFlow{base: diagEvent{UID: 123}}
	c, cancel := context.WithCancel(f.ctx(context.Background()))
	child := diagStreamRoot(c)
	cancel()
	if child.Err() != nil || child.Value(diagKey{}) != f {
		t.Fatal("context")
	}
}
