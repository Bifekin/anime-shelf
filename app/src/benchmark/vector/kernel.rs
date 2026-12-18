#![no_std]

// Mirror the signed dot products of the ASV3 scanner. Its three vector lengths
// all fit into i32 even when both inputs contain only -128.
#[inline(always)]
unsafe fn dot<const N: usize>(left: *const i8, right: *const i8) -> i32 {
    let a = &*(left as *const [i8; N]);
    let b = &*(right as *const [i8; N]);
    let mut sum = 0;
    for i in 0..N {
        sum += i32::from(a[i]) * i32::from(b[i]);
    }
    sum
}

/// # Safety
/// Each non-null pointer must reference at least `len` readable i8 values
/// for this synchronous call. No buffer is retained.
#[no_mangle]
pub unsafe extern "C" fn trial_dot(left: *const i8, right: *const i8, len: i32) -> i32 {
    if left.is_null() || right.is_null() {
        return 0;
    }
    match len {
        384 => dot::<384>(left, right),
        512 => dot::<512>(left, right),
        64 => dot::<64>(left, right),
        _ => 0,
    }
}
