# Arithmetic: numbers, register and immediate instructions. No jumps, no memory.
    addi x1, x0, 5
    addi x2, x0, -3
    addi x3, x1, 7
    add  x4, x1, x2
    sub  x5, x1, x2
    sub  x6, x2, x1
    and  x7, x2, x3
    or   x8, x1, x3
    xor  x9, x2, x3
    andi x10, x2, 0xf0
    ori  x11, x1, 0x70
    xori x12, x3, -1
    slt  x13, x2, x1        # -3 < 5: 1
    sltu x14, x2, x1        # as a number without a sign, -3 is large: 0
    slti x15, x1, -1        # 0, and x15 is already 0
    sltiu x16, x1, -1       # 1
    slli x17, x1, 4
    srli x18, x2, 28
    srai x19, x2, 1
    sll  x20, x1, x3        # shift by 12
    srl  x21, x2, x1
    sra  x22, x2, x1
    addi x23, x0, 33
    sll  x24, x1, x23       # only the lowest 5 bits count: shift by 1
    lui  x25, 0x12345
    addi x25, x25, 0x678
    auipc x26, 0x1
    addi x0, x1, 1          # x0 stays 0
    add  x27, x0, x1        # 5
    add  x28, x25, x2
    sub  x29, x0, x28
    add  x30, x29, x29
    xor  x31, x30, x25
end:
    jal  x0, end
