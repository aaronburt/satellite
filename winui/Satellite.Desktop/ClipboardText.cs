using System.Runtime.InteropServices;
using Satellite.Core.ViewModels;
using Windows.ApplicationModel.DataTransfer;

namespace Satellite.Desktop;

internal static class ClipboardText
{
    /// <summary>Copies text and says so.</summary>
    public static void Copy(string text, string done)
    {
        try
        {
            var data = new DataPackage();
            data.SetText(text);
            Clipboard.SetContent(data);
            // Keeps the text there after this program ends.
            Clipboard.Flush();
            App.Host.Session.Notify(NoticeKind.Success, done);
        }
        catch (COMException)
        {
            App.Host.Session.Notify(NoticeKind.Error, "Could not copy. Another program is using the clipboard.");
        }
    }
}
