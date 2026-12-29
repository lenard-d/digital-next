# A loop: writes 1, 4, 9, ... 64 into memory and adds the numbers up again.
    addi x1, x0, 0x200      # address
    addi x2, x0, 1          # step to the next square: 1, 3, 5, ...
    addi x3, x0, 0          # square
    addi x4, x0, 8          # how many are left
store:
    add  x3, x3, x2
    addi x2, x2, 2
    sw   x3, 0(x1)
    addi x1, x1, 4
    addi x4, x4, -1
    bne  x4, x0, store
    addi x5, x0, 0x200
    addi x6, x0, 0          # sum
load:
    lw   x7, 0(x5)
    add  x6, x6, x7
    addi x5, x5, 4
    blt  x5, x1, load
end:
    jal  x0, end            # x6 is 204
