# Function calls: factorial(4) calls itself. x2 is the stack pointer, x1 the return address.
    addi x2, x0, 0x300
    addi x10, x0, 4
    jal  x1, factorial
    addi x20, x10, 0        # 24
    lui  x5, %hi(double)
    addi x5, x5, %lo(double)
    jalr x1, 0(x5)
    addi x21, x10, 0        # 48
end:
    jal  x0, end

factorial:
    addi x2, x2, -8
    sw   x1, 4(x2)
    sw   x10, 0(x2)
    addi x6, x0, 2
    blt  x10, x6, one
    addi x10, x10, -1
    jal  x1, factorial
    lw   x7, 0(x2)          # n
    addi x11, x10, 0        # factorial(n - 1)
    addi x10, x0, 0
multiply:
    add  x10, x10, x11
    addi x7, x7, -1
    bne  x7, x0, multiply
    jal  x0, return
one:
    addi x10, x0, 1
return:
    lw   x1, 4(x2)
    addi x2, x2, 8
    jalr x0, 0(x1)

double:
    add  x10, x10, x10
    jalr x0, 0(x1)
