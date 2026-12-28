using System.IO;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media.Imaging;
using Gateway.Desktop.Core;
using Microsoft.Win32;
using Path = System.IO.Path;

namespace Gateway.Desktop;

public partial class MainWindow
{
    private Border RouterMeshPanel(int view)
    {
        var form = Ui.Column(Ui.Text("OpenRouter Global stores results. Zero data retention is unavailable. This separate cloud route uses only the key entered here.", 14, "MutedBrush"),
            Ui.Text("OpenRouter inference key · not saved", 14, bold: true));
        var key = new PasswordBox { MaxLength = 512, Padding = new Thickness(7) };
        AutomationProperties.SetName(key, "OpenRouter inference key");
        form.Children.Add(key);
        var fetch = StudioButton("Check models and prices");
        form.Children.Add(Ui.Actions(fetch));
        var options = Ui.Column();
        var model = Ui.Select(options, "Model and base price · options may cost extra", []);
        var prompt = Ui.Field(options, "Description · text models only");
        var faces = Ui.Field(options, "Target faces · when supported", "20000");
        var pbr = Ui.Toggle(options, "PBR materials", true);
        var add = StudioButton("Add front image");
        var remove = StudioButton("Remove last image");
        var photoControls = Ui.Actions(add, remove);
        var listing = Ui.Text("", 14, "MutedBrush");
        var submit = StudioButton("Generate GLB · Paid", true);
        options.Children.Add(photoControls);
        options.Children.Add(listing);
        options.Children.Add(Ui.Actions(submit));
        form.Children.Add(options);
        var state = Ui.Text("", 14, "SecondaryBrush", true);
        AutomationProperties.SetLiveSetting(state, AutomationLiveSetting.Polite);
        var resume = StudioButton("Resume tracking");
        var pause = StudioButton("Stop tracking");
        var forget = StudioButton("Clear tracking");
        var panel = Ui.Column(form, state, Ui.Actions(resume, pause, forget));
        string[] views = ["Front", "Back", "Left", "Right"];
        var images = new List<(string Name, RouterMesh.Photo Data)>();
        string receipt = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "NexusAI", "3DStudio", "openrouter-job");
        string? id = null;
        CancellationTokenSource? work = null;
        bool Active() => !closed && epoch == view;
        void Update()
        {
            bool ready = work == null;
            using var password = key.SecurePassword;
            bool entered = password.Length > 0;
            form.IsEnabled = ready;
            fetch.IsEnabled = entered && id == null;
            options.Visibility = model.Items.Count > 0 && id == null ? Visibility.Visible : Visibility.Collapsed;
            var offer = model.SelectedItem as RouterMesh.Offer;
            bool image = offer?.Image == true;
            photoControls.Visibility = image ? Visibility.Visible : Visibility.Collapsed;
            prompt.IsEnabled = !image;
            faces.IsEnabled = offer?.MinFaces > 0;
            pbr.Visibility = offer?.Pbr == true ? Visibility.Visible : Visibility.Collapsed;
            add.IsEnabled = images.Count < (offer?.ExtraViews == true ? 4 : 1);
            add.Content = images.Count < 4 ? "Add " + views[images.Count] + " image" : "All views added";
            remove.IsEnabled = images.Count > 0;
            listing.Text = image ? string.Join("   ·   ", images.Select((photo, i) => $"{views[i]} — {photo.Name}")) :
                $"Up to {offer?.PromptLimit} characters. No photos will be sent.";
            submit.IsEnabled = entered && offer != null && (!image || (images.Count > 0 && images.Count <= (offer.ExtraViews ? 4 : 1)));
            resume.IsEnabled = ready && entered && id != null && RouterMesh.ValidId(id);
            forget.IsEnabled = ready && id != null;
            pause.IsEnabled = !ready && id != null && RouterMesh.ValidId(id);
        }
        void ReadReceipt()
        {
            try
            {
                var file = new FileInfo(receipt);
                id = !file.Exists ? null : file.Length <= 128 && !file.Attributes.HasFlag(FileAttributes.ReparsePoint)
                    ? File.ReadAllText(receipt) : "";
            }
            catch (IOException) { id = ""; }
            catch (UnauthorizedAccessException) { id = ""; }
        }
        string Hint() => id == null ? "" : RouterMesh.ValidId(id)
            ? $"Resume {id} with the original key. Stopping tracking does not cancel charges."
            : "Submission unconfirmed. Check OpenRouter activity before clearing tracking or submitting again.";
        void Clear()
        {
            string? previous = id;
            ReadReceipt();
            if (id != previous)
                throw new RouterMesh.Problem("The tracked job changed. Reopen 3D Studio.");
            // Never clear another window's in-flight reservation, even if it has no ID yet.
            using var held = new FileStream(receipt, FileMode.Open, FileAccess.Read, FileShare.Delete);
            using var reader = new StreamReader(held);
            if (held.Length > 128 || reader.ReadToEnd() != previous)
                throw new RouterMesh.Problem("The tracked job changed. Reopen 3D Studio.");
            File.Delete(receipt);
            id = null;
        }
        async Task Perform(Func<RouterMesh, CancellationToken, Task> action)
        {
            if (!Active() || work != null) return;
            using var current = new CancellationTokenSource(TimeSpan.FromMinutes(40));
            work = current;
            Update();
            try { await action(new RouterMesh(key.Password.Trim()), current.Token); }
            catch (Exception error)
            {
                ReadReceipt();
                state.Text = (error is RouterMesh.Problem ? error.Message : error is OperationCanceledException
                    ? "Tracking stopped or the request timed out." : "Check your connection, input file and local storage.") + " " + Hint();
            }
            finally { work = null; Update(); }
        }
        async Task Track(RouterMesh api, CancellationToken token, string? expectedModel)
        {
            string job = id!;
            Update();
            while (true)
            {
                var status = await api.Poll(job, token, expectedModel);
                token.ThrowIfCancellationRequested();
                if (status.State is "failed" or "expired")
                {
                    Clear();
                    state.Text = $"OpenRouter job {status.State}. Check provider activity.";
                    return;
                }
                if (status.State == "completed")
                {
                    state.Text = "Downloading GLB…";
                    string directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyDocuments), "NexusAI-3D");
                    var path = await Task.Run(() => api.Download(job, directory, token), token);
                    state.Text = (status.Cost is decimal cost ? $"Charged USD {cost}. " : "") + "Saved GLB to " + path;
                    try { Clear(); }
                    catch (Exception error) when (error is IOException or UnauthorizedAccessException or RouterMesh.Problem)
                    {
                        ReadReceipt();
                        state.Text += " Could not clear tracking. Check the saved file before resuming.";
                    }
                    return;
                }
                state.Text = status.State == "queued" ? "Queued at OpenRouter…" : "Generating the mesh…";
                await Task.Delay(TimeSpan.FromSeconds(7), token);
            }
        }
        key.PasswordChanged += (_, _) =>
        {
            model.ItemsSource = null;
            images.Clear();
            prompt.Clear();
            state.Text = Hint();
            Update();
        };
        model.SelectionChanged += (_, _) => Update();
        fetch.Click += (_, _) => Run(() => Perform(async (api, token) =>
        {
            model.ItemsSource = null;
            state.Text = "Checking Global access and prices…";
            var offers = await api.Discover(token);
            model.ItemsSource = offers;
            model.SelectedIndex = offers.Length > 0 ? 0 : -1;
            state.Text = offers.Length == 0 ? "No priced GLB models available for this key." : "Review the model, base price and settings before sending.";
        }));
        add.Click += (_, _) => Run(() => Perform(async (_, token) =>
        {
            var picker = new OpenFileDialog { Filter = "Reference image|*.png;*.jpg;*.jpeg", CheckFileExists = true };
            if (picker.ShowDialog(this) != true || !Active()) return;
            string path = picker.FileName;
            int maxSide = (model.SelectedItem as RouterMesh.Offer)?.MaxSide ?? 1024;
            var image = await Task.Run(() => RouterPhoto(path, maxSide), token);
            images.Add((Path.GetFileName(path), image));
        }));
        remove.Click += (_, _) => { if (images.Count > 0) images.RemoveAt(images.Count - 1); Update(); };
        submit.Click += (_, _) => Run(() => Perform(async (api, token) =>
        {
            if (model.SelectedItem is not RouterMesh.Offer offer || id != null) return;
            int.TryParse(faces.Text, out int target);
            RouterMesh.Photo[] refs = offer.Image ? images.Select(x => x.Data).ToArray() : [];
            string description = offer.Image ? "" : prompt.Text;
            bool materials = pbr.IsChecked == true;
            string source = offer.Image ? listing.Text : "The description";
            if (MessageBox.Show(this, $"{offer}\n{source} will be sent to OpenRouter Global. Results are retained. Extra views and options can increase the charge.",
                "Submit paid 3D job?", MessageBoxButton.OKCancel, MessageBoxImage.Question, MessageBoxResult.Cancel) != MessageBoxResult.OK || !Active()) return;
            state.Text = "Rechecking offer and submitting once…";
            string accepted = await Task.Run(() => api.Submit(offer, description, refs, target, materials, () =>
            {
                Directory.CreateDirectory(Path.GetDirectoryName(receipt)!);
                return new FileStream(receipt, FileMode.CreateNew, FileAccess.Write, FileShare.Delete, 128, FileOptions.WriteThrough);
            }, token), token);
            id = accepted;
            token.ThrowIfCancellationRequested();
            await Track(api, token, offer.Id);
        }));
        resume.Click += (_, _) => Run(() => Perform((api, token) => Track(api, token, null)));
        pause.Click += (_, _) => work?.Cancel();
        forget.Click += (_, _) => Run(() => Perform((_, _) =>
        {
            if (MessageBox.Show(this, "Remove this job ID from the PC? This cannot cancel a job or reverse charges.",
                "Clear tracking", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) == MessageBoxResult.Yes)
            {
                Clear();
                state.Text = "Tracking cleared.";
            }
            return Task.CompletedTask;
        }));
        var cloud = new Expander { Header = "OpenRouter   ·   Paid cloud generation", Content = panel };
        var card = Ui.Card(cloud);
        card.Unloaded += (_, _) => { work?.Cancel(); key.Clear(); };
        cloud.Expanded += (_, _) =>
        {
            if (work != null) return;
            ReadReceipt();
            if (id != null) state.Text = Hint();
            Update();
        };
        Update();
        return card;
    }

    private static RouterMesh.Photo RouterPhoto(string path, int maxSide)
    {
        if (new Uri(path).IsUnc || File.GetAttributes(path).HasFlag(FileAttributes.ReparsePoint))
            throw new RouterMesh.Problem("Select a local PNG or JPEG.");
        using var file = File.OpenRead(path);
        if (file.Length is < 1 or > 4 * 1024 * 1024) throw new RouterMesh.Problem("Choose a PNG or JPEG up to 4 MiB.");
        var decoder = BitmapDecoder.Create(file, BitmapCreateOptions.IgnoreColorProfile, BitmapCacheOption.OnDemand);
        if (decoder is not (PngBitmapDecoder or JpegBitmapDecoder) || decoder.Frames.Count != 1)
            throw new RouterMesh.Problem("Choose a single still PNG or JPEG.");
        var frame = decoder.Frames[0];
        if (frame.PixelWidth is < 1 or > 5000 || frame.PixelHeight is < 1 or > 5000)
            throw new RouterMesh.Problem("Use an image up to 5,000 px on each side.");
        // Re-encode pixels only. Never send the source path, original EXIF or GPS metadata.
        double scale = Math.Min(1d, (double)maxSide / Math.Max(frame.PixelWidth, frame.PixelHeight));
        var scaled = new TransformedBitmap(frame, new System.Windows.Media.ScaleTransform(scale, scale));
        var png = new PngBitmapEncoder();
        png.Frames.Add(BitmapFrame.Create(scaled));
        using var output = new MemoryStream();
        png.Save(output);
        return new RouterMesh.Photo(output.ToArray(), scaled.PixelWidth, scaled.PixelHeight);
    }
}
