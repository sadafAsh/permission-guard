package jakarta.mail;

/** Stands for Jakarta Mail's class of the same name. */
public abstract class Folder {

    public abstract Object getMessages();

    public abstract void expunge();
}
