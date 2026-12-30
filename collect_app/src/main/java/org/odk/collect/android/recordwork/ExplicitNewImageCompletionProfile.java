package org.odk.collect.android.recordwork;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

/**
 * Digest-only reconciliation of a previously independently qualified new-image
 * package with generic protected completion evidence. A generic attempt status
 * does not prove an explicit V2 receipt was consumed for this image. No grant,
 * acknowledgement, resend, endpoint, persistence or authorization is provided.
 * All expected fields must be pinned before dispatch; never derive from status.
 */
final class ExplicitNewImageCompletionProfile {
    private ExplicitNewImageCompletionProfile() {}

    static final class Context {
        final String project,actor,work,source,target,receipt,attempt,sourceInstance,instance,
                targetSchema,parentEnvelope,parentSignature,revision,form,clientRequest;
        Context(String project,String actor,String work,String source,String target,String receipt,
                String attempt,String sourceInstance,String instance,String targetSchema,String parentEnvelope,
                String parentSignature,String revision,String form,String clientRequest) {
            this.project=project;this.actor=actor;this.work=work;this.source=source;this.target=target;
            this.receipt=receipt;this.attempt=attempt;this.sourceInstance=sourceInstance;this.instance=instance;
            this.targetSchema=targetSchema;this.parentEnvelope=parentEnvelope;this.parentSignature=parentSignature;
            this.revision=revision;this.form=form;this.clientRequest=clientRequest;
        }
        List<String> inventoryFields() {
            return List.of(project,actor,work,source,target,receipt,attempt,sourceInstance,instance,
                    targetSchema,parentEnvelope,parentSignature,revision);
        }
    }

    static final class Media {
        final String filename,mime,sha;
        final long bytes;
        Media(String filename,String mime,long bytes,String sha) {
            this.filename=filename;this.mime=mime;this.bytes=bytes;this.sha=sha;
        }
        boolean matches(Media m) {
            return m!=null && filename.equals(m.filename) && mime.equals(m.mime) && bytes==m.bytes && sha.equals(m.sha);
        }
    }

    static final class Pin {
        final Context context;
        final String approvalScope,inventory,reference,packageSha,wire,path,xmlSha;
        final int xmlBytes;
        final Media media;
        Pin(Context context,String approvalScope,String inventory,String reference,String packageSha,
                String wire,String path,int xmlBytes,String xmlSha,Media media) {
            this.context=context;this.approvalScope=approvalScope;this.inventory=inventory;this.reference=reference;
            this.packageSha=packageSha;this.wire=wire;this.path=path;this.xmlBytes=xmlBytes;this.xmlSha=xmlSha;
            this.media=media;
        }
    }

    static final class Attempt {
        final String project,actor,work,source,target,attempt,form,clientRequest,instance,wire,child;
        Attempt(String project,String actor,String work,String source,String target,String attempt,String form,
                String clientRequest,String instance,String wire,String child) {
            this.project=project;this.actor=actor;this.work=work;this.source=source;this.target=target;
            this.attempt=attempt;this.form=form;this.clientRequest=clientRequest;this.instance=instance;
            this.wire=wire;this.child=child;
        }
    }

    static final class Completion {
        final String work,source,sourceInstance,target,form,visitKey,child,instance,xmlSha;
        final int xmlBytes;
        final List<Media> media;
        Completion(String work,String source,String sourceInstance,String target,String form,String visitKey,
                String child,String instance,int xmlBytes,String xmlSha,List<Media> media) {
            this.work=work;this.source=source;this.sourceInstance=sourceInstance;this.target=target;
            this.form=form;this.visitKey=visitKey;this.child=child;this.instance=instance;this.xmlBytes=xmlBytes;
            this.xmlSha=xmlSha;this.media=List.copyOf(media);
        }
    }

    /** Returns a candidate commitment only, never a verified V2 receipt. */
    static String reconcile(Pin p,String state,Attempt a,Completion c) {
        try {
            if (!"COMPLETED_VERIFIED".equals(state) || p==null || a==null || c==null) return null;
            Context b=p.context;
            for(String id:List.of(b.project,b.actor,b.work,b.source,b.target,b.receipt,b.attempt,b.form,b.clientRequest,a.child))
                require(uuid(id));
            require(!b.source.equals(a.child) && instance(b.sourceInstance) && instance(b.instance) &&
                    !b.sourceInstance.equals(b.instance));
            for(String hash:List.of(b.targetSchema,b.parentEnvelope,b.parentSignature,b.revision,p.approvalScope,
                    p.inventory,p.reference,p.packageSha,p.wire,p.xmlSha,p.media.sha)) require(hash(hash));
            require(p.xmlBytes>=1 && p.xmlBytes<=ExplicitNewImageFrozenFrame.MAX_XML &&
                    p.media.bytes>=12 && p.media.bytes<=ExplicitNewImageFrozenFrame.MAX_IMAGE);
            require(p.path!=null && p.path.length()<=128 &&
                    p.path.matches("/[A-Za-z_][A-Za-z0-9_.-]*(/[A-Za-z_][A-Za-z0-9_.-]*){1,2}"));
            for(String segment:p.path.substring(1).split("/"))
                require(!List.of("meta","instanceid","deprecatedid","deviceid").contains(segment.toLowerCase(java.util.Locale.ROOT)));
            String ext="image/png".equals(p.media.mime)?"png":"image/jpeg".equals(p.media.mime)?"jpg":null;
            require(ext!=null && p.media.filename.equals("protected-"+
                    ExplicitNewImageFrozenFrame.sha((b.instance+"\ndirect\n"+p.path+"\n"+p.media.sha)
                        .getBytes(StandardCharsets.UTF_8))+"."+ext));
            var inventory=new java.util.ArrayList<String>();
            inventory.add("DC_EXPLICIT_NEW_IMAGE_INVENTORY_V1");
            inventory.addAll(b.inventoryFields());
            inventory.addAll(List.of(p.path,p.media.filename,p.media.mime,Long.toString(p.media.bytes),p.media.sha));
            require(p.inventory.equals(digest(inventory)) &&
                    p.reference.equals(ExplicitNewImageXmlReferenceProfile.commitment(p.inventory,p.xmlSha,p.xmlBytes)));
            String wire=digest(List.of("DC_PROTECTED_WIRE_V1",b.project,b.actor,b.work,b.source,b.target,b.attempt,
                    b.instance,"AMENDMENT",Integer.toString(p.xmlBytes),p.xmlSha,"1",p.media.filename,
                    p.media.mime,Long.toString(p.media.bytes),p.media.sha));
            require(p.wire.equals(wire) && b.project.equals(a.project) && b.actor.equals(a.actor) &&
                    b.work.equals(a.work) && b.source.equals(a.source) && b.target.equals(a.target) &&
                    b.attempt.equals(a.attempt) && b.form.equals(a.form) && b.clientRequest.equals(a.clientRequest) &&
                    b.instance.equals(a.instance) && p.wire.equals(a.wire));
            require(b.work.equals(c.work) && b.source.equals(c.source) && b.sourceInstance.equals(c.sourceInstance) &&
                    b.target.equals(c.target) && b.form.equals(c.form) && c.visitKey==null &&
                    a.child.equals(c.child) && b.instance.equals(c.instance) && p.xmlBytes==c.xmlBytes &&
                    p.xmlSha.equals(c.xmlSha) && c.media.size()==1 && p.media.matches(c.media.get(0)));
            var fields=new java.util.ArrayList<String>();
            fields.add("DC_EXPLICIT_NEW_IMAGE_COMPLETION_CANDIDATE_V1");
            fields.addAll(b.inventoryFields());
            fields.addAll(List.of(b.form,b.clientRequest,p.approvalScope,p.inventory,p.reference,p.packageSha,p.wire,
                    p.path,Integer.toString(p.xmlBytes),p.xmlSha,p.media.filename,p.media.mime,
                    Long.toString(p.media.bytes),p.media.sha,a.child));
            return digest(fields);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static boolean hash(String s){return s!=null && s.matches("[0-9a-f]{64}");}
    private static boolean uuid(String s) {
        return s!=null && !s.equals("00000000-0000-0000-0000-000000000000") && UUID.fromString(s).toString().equals(s);
    }
    private static boolean instance(String s){return s!=null && s.startsWith("uuid:") && uuid(s.substring(5));}
    private static void require(boolean condition){if(!condition)throw new IllegalArgumentException("Completion candidate mismatch");}
    private static String digest(List<String> fields) {
        try {
            var d=MessageDigest.getInstance("SHA-256");
            for(String field:fields){
                byte[] bytes=field.getBytes(StandardCharsets.UTF_8);
                d.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
                d.update(bytes);
            }
            byte[] hash=d.digest();
            StringBuilder result=new StringBuilder(64);
            for(byte v:hash){result.append(Character.forDigit((v>>>4)&15,16));result.append(Character.forDigit(v&15,16));}
            return result.toString();
        } catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
}
