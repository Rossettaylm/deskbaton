package org.deskbaton.irprobe;
final class Nec {
    static final int HZ=38000;
    static int[] pattern(int command) {
        if(command<0 || command>255) throw new IllegalArgumentException();
        int[] times=new int[67];
        times[0]=9000;
        times[1]=4500;
        int i=2;
        for(int b:new int[]{0x10,0xe7,command,command^0xff}) {
            for(int n=0;n<8;n++) {
                times[i++]=562;
                times[i++]=(b & (1<<n))==0 ? 562 : 1687;
            }
        }
        times[i]=562;
        return times;
    }
}
