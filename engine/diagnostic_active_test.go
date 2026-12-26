//go:build diagactive

package main

import (
    "os"
    "testing"
)

// Run the original regression suite with observation enabled for the full process.
func TestMain(m *testing.M) {
    diagCommand(1)
    status := m.Run()
    diagCommand(2)
    os.Exit(status)
}
