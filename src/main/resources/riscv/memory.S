# Load and store: words, half words and bytes. The data is at address 0x200.
    addi x1, x0, 0x200
    addi x2, x0, 0x123
    sw   x2, 0(x1)
    lw   x3, 0(x1)
    addi x4, x0, -2
    sw   x4, 4(x1)
    lw   x5, 4(x1)
    sw   x2, 12(x1)
    lw   x6, 12(x1)
    addi x7, x1, 16
    sw   x4, -8(x7)         # a negative offset: address 0x208
    lw   x8, 8(x1)
    addi x9, x0, 0x7a
    sb   x9, 0(x1)          # changes only the lowest byte
    lw   x10, 0(x1)
    addi x11, x0, -127
    sb   x11, 5(x1)
    sb   x9, 6(x1)
    sb   x11, 7(x1)
    lw   x12, 4(x1)
    lb   x13, 5(x1)         # with sign
    lbu  x14, 5(x1)         # without sign
    lb   x15, 6(x1)
    lbu  x16, 7(x1)
    addi x17, x0, -1000
    sh   x17, 8(x1)
    sh   x2, 14(x1)
    lw   x18, 8(x1)
    lw   x19, 12(x1)
    lh   x20, 8(x1)
    lhu  x21, 8(x1)
    lh   x22, 14(x1)
end:
    jal  x0, end
