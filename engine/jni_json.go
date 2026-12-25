package main

import (
	"fmt"
	"strings"
	"unicode/utf16"
)

// Keep NewStringUTF input in the common subset of UTF-8 and Modified UTF-8.
func jniSafeJSON(s string) string {
	if strings.IndexFunc(s, func(r rune) bool { return r > 0xffff }) < 0 {
		return s
	}
	var out strings.Builder
	for _, r := range s {
		if r <= 0xffff {
			out.WriteRune(r)
			continue
		}
		a, b := utf16.EncodeRune(r)
		fmt.Fprintf(&out, "\\u%04x\\u%04x", a, b)
	}
	return out.String()
}
