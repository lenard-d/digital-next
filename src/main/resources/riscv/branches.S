# Branches: each condition once true and once false. Bit 0 to 5 of x10 show the way.
# A branch that is wrong changes x12.
    addi x1, x0, 5
    addi x2, x0, -5
    addi x3, x0, 5
    addi x10, x0, 0
    beq  x1, x3, equal
    addi x12, x0, 1
equal:
    addi x10, x10, 1
    beq  x1, x2, wrong
    bne  x1, x2, different
    addi x12, x0, 2
different:
    addi x10, x10, 2
    bne  x1, x3, wrong
    blt  x2, x1, less       # -5 < 5
    addi x12, x0, 3
less:
    addi x10, x10, 4
    blt  x1, x2, wrong
    bge  x1, x3, atleast    # 5 >= 5
    addi x12, x0, 4
atleast:
    addi x10, x10, 8
    bge  x2, x1, wrong
    bltu x1, x2, below      # without a sign, -5 is large
    addi x12, x0, 5
below:
    addi x10, x10, 16
    bltu x2, x1, wrong
    bgeu x2, x1, above
    addi x12, x0, 6
above:
    addi x10, x10, 32
    bgeu x1, x2, wrong
    addi x11, x10, 1        # 64
end:
    jal  x0, end
wrong:
    addi x12, x0, -1
    jal  x0, end
