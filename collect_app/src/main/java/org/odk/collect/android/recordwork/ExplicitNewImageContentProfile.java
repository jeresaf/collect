package org.odk.collect.android.recordwork;

import java.util.Arrays;
import java.util.zip.CRC32;
import java.util.zip.Inflater;

/**
 * Identical bounded single-image framing on backend and Android, before
 * either native decoder allocates pixels. Initially supports only RGB/RGBA
 * 8-bit non-interlaced PNG (no ancillary chunks), or 8-bit single-scan
 * baseline JPEG with optional thumbnail-free JFIF APP0. No metadata, restart
 * intervals, trailing bytes or unsupported encoding. No decode authority.
 */
final class ExplicitNewImageContentProfile {
    static final int MAX_BYTES = 1_500_000;
    static final int MAX_DIMENSION = 4096;
    static final long MAX_PIXELS = 4_194_304L;
    private static final int[] PNG = {0x89,0x50,0x4e,0x47,13,10,26,10};

    static final class Dimensions {
        final int width, height;
        Dimensions(int width, int height) { this.width = width; this.height = height; }
    }

    private ExplicitNewImageContentProfile() {}

    static Dimensions inspect(String mime, byte[] data) {
        try {
            require(data != null && data.length >= 12 && data.length <= MAX_BYTES);
            if ("image/png".equals(mime)) return png(data);
            if ("image/jpeg".equals(mime)) return jpeg(data);
            return null;
        } catch (Exception rejected) {
            return null;
        }
    }

    private static Dimensions bounds(long width, long height) {
        require(width > 0 && width <= MAX_DIMENSION && height > 0 && height <= MAX_DIMENSION &&
                width * height <= MAX_PIXELS);
        return new Dimensions((int)width,(int)height);
    }

    private static Dimensions png(byte[] data) throws Exception {
        for (int i=0; i<PNG.length; i++) require(u8(data,i) == PNG[i]);
        byte[] compressed = new byte[data.length];
        int total = 0, at = 8, chunks = 0, channels = 0;
        Dimensions dimensions = null;
        try {
            while (at < data.length) {
                require(++chunks <= 1024 && data.length-at >= 12);
                long length = u32(data,at);
                require(length <= data.length-at-12);
                int n = (int)length, type = at+4, start = at+8, end = start+n;
                var crc = new CRC32();
                crc.update(data,type,4+n);
                require(crc.getValue() == u32(data,end));
                at = end+4;
                if (tag(data,type,"IHDR")) {
                    require(chunks == 1 && n == 13);
                    dimensions = bounds(u32(data,start),u32(data,start+4));
                    int color = u8(data,start+9);
                    require(u8(data,start+8) == 8 && (color == 2 || color == 6) &&
                            u8(data,start+10) == 0 && u8(data,start+11) == 0 && u8(data,start+12) == 0);
                    channels = color == 2 ? 3 : 4;
                } else if (tag(data,type,"IDAT")) {
                    require(dimensions != null && n > 0 && total+n <= compressed.length);
                    System.arraycopy(data,start,compressed,total,n);
                    total += n;
                } else if (tag(data,type,"IEND")) {
                    require(dimensions != null && total > 0 && n == 0 && at == data.length);
                    // Prove complete single zlib stream and exact bounded row
                    // count (native decoder independently reconstructs pixels).
                    verifyPngRows(compressed,total,dimensions,channels);
                    return dimensions;
                } else {
                    throw new IllegalArgumentException("Unsupported image chunk");
                }
            }
            throw new IllegalArgumentException("Incomplete image");
        } finally {
            Arrays.fill(compressed,(byte)0);
        }
    }

    private static void verifyPngRows(byte[] compressed, int total, Dimensions size, int channels) throws Exception {
        var inflater = new Inflater(false);
        byte[] row = new byte[1+size.width*channels];
        try {
            inflater.setInput(compressed,0,total);
            for (int y=0; y<size.height; y++) {
                int have = 0;
                while (have < row.length) {
                    int count = inflater.inflate(row,have,row.length-have);
                    require(count > 0);
                    have += count;
                }
                require(u8(row,0) <= 4);
            }
            require(inflater.inflate(row,0,1) == 0 && inflater.finished() &&
                    inflater.getRemaining() == 0 && !inflater.needsDictionary());
        } finally {
            inflater.end();
            Arrays.fill(row,(byte)0);
        }
    }

    private static Dimensions jpeg(byte[] data) {
        require(u8(data,0)==0xff && u8(data,1)==0xd8);
        int at=2, markers=0, componentCount=0, quantTables=0, dcTables=0, acTables=0;
        Dimensions dimensions=null;
        boolean jfif=false;
        int[] componentIds=new int[3], componentQuant=new int[3], componentH=new int[3], componentV=new int[3];
        Huffman[] dc = new Huffman[4], ac = new Huffman[4];
        int maxH=0, maxV=0;
        while (at < data.length) {
            require(++markers <= 64 && data.length-at >= 4 && u8(data,at++) == 0xff);
            int marker=u8(data,at++);
            int length=u16(data,at);
            require(length >= 2 && length <= data.length-at);
            int start=at+2, end=at+length;
            at=end;
            switch (marker) {
                case 0xe0: // Optional exact JFIF metadata-free header, no thumbnails.
                    require(markers==1 && !jfif && length==16 && tag(data,start,"JFIF") &&
                            u8(data,start+4)==0 && u8(data,start+5)==1 &&
                            u8(data,start+7)<=2 && u16(data,start+8)>0 && u16(data,start+10)>0 &&
                            u8(data,start+12)==0 && u8(data,start+13)==0);
                    jfif=true;
                    break;
                case 0xdb: // DQT: baseline 8-bit quantization tables only.
                    require(start < end);
                    for (int q=start; q<end; q+=65) {
                        require(end-q>=65);
                        int id=u8(data,q);
                        require(id<=3 && (quantTables & (1<<id))==0);
                        quantTables |= 1<<id;
                        for (int i=q+1;i<q+65;i++) require(u8(data,i)>0);
                    }
                    break;
                case 0xc4: // DHT: bounded distinct baseline Huffman tables.
                    require(start < end);
                    for (int p=start; p<end;) {
                        require(end-p>=17);
                        int clsId=u8(data,p++);
                        int cls=clsId>>4, id=clsId&15;
                        require(cls<=1 && id<=3);
                        int mask=1<<id;
                        if (cls==0) { require((dcTables&mask)==0); dcTables|=mask; }
                        else { require((acTables&mask)==0); acTables|=mask; }
                        int symbols=0, slots=1;
                        int[] counts=new int[16];
                        for (int i=0;i<16;i++) {
                            int count=u8(data,p++);
                            counts[i]=count;
                            slots=slots*2-count;
                            require(slots>=0);
                            symbols+=count;
                        }
                        // No all-ones code (ones are reserved for scan padding).
                        require(slots>0 && symbols>0 && symbols<=256 && symbols<=end-p);
                        Huffman table=new Huffman(counts,data,p,symbols,cls);
                        if (cls==0) dc[id]=table; else ac[id]=table;
                        p+=symbols;
                    }
                    break;
                case 0xc0: // SOF0: 8-bit baseline, grayscale or RGB/YCbCr.
                    require(dimensions==null && end-start>=6 && u8(data,start)==8);
                    dimensions=bounds(u16(data,start+3),u16(data,start+1));
                    componentCount=u8(data,start+5);
                    require((componentCount==1 || componentCount==3) && end-start==6+3*componentCount);
                    int blocks=0;
                    for (int i=0;i<componentCount;i++) {
                        int p=start+6+3*i, id=u8(data,p), hv=u8(data,p+1), q=u8(data,p+2);
                        for (int k=0;k<i;k++) require(componentIds[k]!=id);
                        int h=hv>>4, v=hv&15;
                        require(h>=1 && h<=4 && v>=1 && v<=4 && q<=3);
                        blocks+=h*v;
                        componentIds[i]=id;
                        componentQuant[i]=q;
                        componentH[i]=h; componentV[i]=v;
                        maxH=Math.max(maxH,h); maxV=Math.max(maxV,v);
                    }
                    require(blocks<=10 && (componentCount!=1 || (maxH==1 && maxV==1)));
                    break;
                case 0xda: // Exactly one interleaved sequential baseline scan.
                    require(dimensions!=null && end-start==4+2*componentCount &&
                            u8(data,start)==componentCount);
                    int seen=0;
                    int[] scanIndex=new int[componentCount], scanDc=new int[componentCount], scanAc=new int[componentCount];
                    for (int i=0;i<componentCount;i++) {
                        int id=u8(data,start+1+2*i), tbl=u8(data,start+2+2*i);
                        int found=-1;
                        for (int k=0;k<componentCount;k++) if (componentIds[k]==id) found=k;
                        require(found>=0 && (seen&(1<<found))==0 && (quantTables&(1<<componentQuant[found]))!=0);
                        int d=tbl>>4, a=tbl&15;
                        require(d<=3 && a<=3 && (dcTables&(1<<d))!=0 && (acTables&(1<<a))!=0);
                        scanIndex[i]=found; scanDc[i]=d; scanAc[i]=a;
                        seen|=1<<found;
                    }
                    require(u8(data,end-3)==0 && u8(data,end-2)==63 && u8(data,end-1)==0);
                    // Decode the baseline entropy syntax without reconstructing
                    // pixel data. Every bounded MCU/block must exist before EOI.
                    // This rejects a short scan with a fabricated EOI even when
                    // a permissive platform decoder might conceal the loss.
                    int mcuWidth=maxH*8, mcuHeight=maxV*8;
                    int columns=(dimensions.width+mcuWidth-1)/mcuWidth;
                    int rows=(dimensions.height+mcuHeight-1)/mcuHeight;
                    Entropy entropy=new Entropy(data,end);
                    for (int y=0;y<rows;y++) for (int x=0;x<columns;x++)
                        for (int i=0;i<componentCount;i++) {
                            int component=scanIndex[i];
                            for (int block=0;block<componentH[component]*componentV[component];block++)
                                verifyBlock(entropy,dc[scanDc[i]],ac[scanAc[i]]);
                        }
                    entropy.finish();
                    return dimensions;
                default:
                    throw new IllegalArgumentException("Unsupported JPEG marker");
            }
        }
        throw new IllegalArgumentException("Incomplete JPEG");
    }

    private static final class Huffman {
        private final int[] min=new int[17], max=new int[17], offset=new int[17];
        private final int[] symbols;
        Huffman(int[] counts,byte[] data,int at,int size,int cls) {
            symbols=new int[size];
            boolean[] seen=new boolean[256];
            for (int i=0;i<size;i++) {
                int symbol=u8(data,at+i);
                require(!seen[symbol]);
                seen[symbol]=true;
                if (cls==0) require(symbol<=11);
                else require(symbol==0 || symbol==0xf0 || (symbol&15)>=1 && (symbol&15)<=10);
                symbols[i]=symbol;
            }
            int code=0, index=0;
            for (int length=1;length<=16;length++) {
                int count=counts[length-1];
                min[length]=code;
                max[length]=code+count-1;
                offset[length]=index-code;
                index+=count;
                code=(code+count)<<1;
            }
            require(index==size);
        }
        int read(Entropy bits) {
            int code=0;
            for (int length=1;length<=16;length++) {
                code=(code<<1)|bits.bit();
                if (code>=min[length] && code<=max[length]) return symbols[code+offset[length]];
            }
            throw new IllegalArgumentException("Invalid JPEG entropy code");
        }
    }

    private static final class Entropy {
        private final byte[] data;
        private int at, remaining, current;
        Entropy(byte[] data,int at) { this.data=data; this.at=at; }
        int bit() {
            if (remaining==0) {
                require(at<data.length);
                current=u8(data,at++);
                if (current==0xff) require(at<data.length && u8(data,at++)==0);
                remaining=8;
            }
            return (current>>--remaining)&1;
        }
        void skip(int count) {
            require(count>=0 && count<=11);
            for (int i=0;i<count;i++) bit();
        }
        void finish() {
            int mask=(1<<remaining)-1;
            require((current&mask)==mask && at+2==data.length &&
                    u8(data,at)==0xff && u8(data,at+1)==0xd9);
        }
    }

    private static void verifyBlock(Entropy bits,Huffman dc,Huffman ac) {
        require(dc!=null && ac!=null);
        bits.skip(dc.read(bits));
        int index=1;
        while (index<64) {
            int symbol=ac.read(bits);
            if (symbol==0) return;
            if (symbol==0xf0) {
                index+=16;
                require(index<=64);
            } else {
                index+=symbol>>4;
                require(index<64);
                bits.skip(symbol&15);
                index++;
            }
        }
    }

    private static boolean tag(byte[] data,int at,String value) {
        for (int i=0;i<value.length();i++) if (u8(data,at+i)!=value.charAt(i)) return false;
        return true;
    }
    private static int u8(byte[] data,int at) { return data[at]&255; }
    private static int u16(byte[] data,int at) { return (u8(data,at)<<8)|u8(data,at+1); }
    private static long u32(byte[] data,int at) { return ((long)u16(data,at)<<16)|u16(data,at+2); }
    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Unsupported image content profile");
    }
}
