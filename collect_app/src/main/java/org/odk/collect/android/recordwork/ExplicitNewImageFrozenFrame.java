package org.odk.collect.android.recordwork;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Exact two-part canonical freeze frame, not HTTP multipart or an upload grant.
 * One native XML payload, one image payload, fixed ordered ASCII metadata,
 * no duplicate/trailing parts. Callers must authenticate the signed inventory
 * and native reference independently and treat the byte arrays as sensitive.
 */
final class ExplicitNewImageFrozenFrame {
    static final int MAX_IMAGE=1_500_000;
    static final int MAX_XML=8_388_608;
    static final int MAX_FRAME=MAX_IMAGE+MAX_XML+1024;
    private static final String DOMAIN="DC_EXPLICIT_NEW_IMAGE_FROZEN_FRAME_V1";
    private ExplicitNewImageFrozenFrame() {}

    static final class Parts implements AutoCloseable {
        final String scopeSha,inventorySha,path,filename,mime,xmlSha,imageSha,referenceSha,packageSha;
        final byte[] xml,image;
        private Parts(String scopeSha,String inventorySha,String path,String filename,String mime,
                      String xmlSha,String imageSha,String referenceSha,String packageSha,byte[] xml,byte[] image) {
            this.scopeSha=scopeSha; this.inventorySha=inventorySha; this.path=path; this.filename=filename;
            this.mime=mime; this.xmlSha=xmlSha; this.imageSha=imageSha; this.referenceSha=referenceSha;
            this.packageSha=packageSha; this.xml=xml; this.image=image;
        }
        @Override public void close() { Arrays.fill(xml,(byte)0); Arrays.fill(image,(byte)0); }
    }

    static byte[] encode(String scopeSha,String inventorySha,String path,String filename,String mime,
                         byte[] xml,byte[] image) {
        require(xml!=null && xml.length>0 && xml.length<=MAX_XML && image!=null &&
                image.length>=12 && image.length<=MAX_IMAGE);
        metadata(scopeSha,inventorySha,path,filename,mime);
        byte[] x=xml.clone(), m=image.clone();
        try {
            String xs=sha(x), ms=sha(m);
            String reference=ExplicitNewImageXmlReferenceProfile.commitment(inventorySha,xs,x.length);
            String[] fields={DOMAIN,scopeSha,inventorySha,path,filename,mime,xs,ms,reference};
            int size=8+x.length+m.length;
            for(String field:fields) size+=4+field.length();
            require(size<=MAX_FRAME);
            ByteBuffer out=ByteBuffer.allocate(size);
            for(String field:fields) write(out,field.getBytes(StandardCharsets.US_ASCII));
            write(out,x); write(out,m);
            require(!out.hasRemaining());
            return out.array();
        } finally { Arrays.fill(x,(byte)0); Arrays.fill(m,(byte)0); }
    }

    static Parts open(byte[] frame,String expectedScopeSha,String expectedInventorySha,String expectedPackageSha) {
        require(frame!=null && frame.length>0 && frame.length<=MAX_FRAME &&
                hash(expectedScopeSha) && hash(expectedInventorySha) && hash(expectedPackageSha));
        byte[] snapshot=frame.clone(), xml=null, image=null;
        try {
            String packageSha=sha(snapshot);
            require(packageSha.equals(expectedPackageSha));
            ByteBuffer in=ByteBuffer.wrap(snapshot);
            require(DOMAIN.equals(readText(in,64)));
            String scope=readText(in,64), inventory=readText(in,64), path=readText(in,128);
            String filename=readText(in,80), mime=readText(in,16);
            String xs=readText(in,64), ms=readText(in,64), reference=readText(in,64);
            metadata(scope,inventory,path,filename,mime);
            require(scope.equals(expectedScopeSha) && inventory.equals(expectedInventorySha) &&
                    hash(xs) && hash(ms) && hash(reference));
            xml=read(in,1,MAX_XML); image=read(in,12,MAX_IMAGE);
            require(!in.hasRemaining() && xs.equals(sha(xml)) && ms.equals(sha(image)) &&
                    reference.equals(ExplicitNewImageXmlReferenceProfile.commitment(inventory,xs,xml.length)));
            Parts result=new Parts(scope,inventory,path,filename,mime,xs,ms,reference,packageSha,xml,image);
            xml=null; image=null;
            return result;
        } finally {
            Arrays.fill(snapshot,(byte)0);
            if(xml!=null) Arrays.fill(xml,(byte)0);
            if(image!=null) Arrays.fill(image,(byte)0);
        }
    }

    private static void metadata(String scope,String inventory,String path,String name,String mime) {
        require(hash(scope) && hash(inventory) && path!=null && path.length()<=128 &&
                path.matches("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}") &&
                name!=null && ("image/png".equals(mime) && name.matches("protected-[0-9a-f]{64}\\.png") ||
                "image/jpeg".equals(mime) && name.matches("protected-[0-9a-f]{64}\\.jpg")));
    }
    private static void write(ByteBuffer out,byte[] bytes){out.putInt(bytes.length);out.put(bytes);}
    private static byte[] read(ByteBuffer in,int min,int max) {
        require(in.remaining()>=4);
        int size=in.getInt();
        require(size>=min && size<=max && size<=in.remaining());
        byte[] bytes=new byte[size]; in.get(bytes); return bytes;
    }
    private static String readText(ByteBuffer in,int max) {
        byte[] bytes=read(in,1,max);
        for(byte value:bytes) require(value>=32 && value<=126);
        return new String(bytes,StandardCharsets.US_ASCII);
    }
    private static boolean hash(String value){return value!=null && value.matches("[0-9a-f]{64}");}
    static String sha(byte[] bytes) {
        try {
            var digest=MessageDigest.getInstance("SHA-256").digest(bytes);
            var out=new StringBuilder(64);
            for(byte b:digest){int n=b&255;out.append("0123456789abcdef".charAt(n>>>4)).append("0123456789abcdef".charAt(n&15));}
            return out.toString();
        } catch(Exception e){throw new IllegalStateException(e);}
    }
    private static void require(boolean value){if(!value)throw new IllegalArgumentException("Invalid frozen image package");}
}
