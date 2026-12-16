package peer

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"

	"github.com/chinmay28/thought-mesh/server/internal/cloud"
)

// Client is the calling side's view of another Thought Mesh: the routes a
// Receiver answers, as Go calls. It carries no state between calls.
type Client struct {
	// BaseURL is the other server, as NormalizeURL returns it.
	BaseURL string
	// Self is how this server names itself to the other.
	Self Caller
	// HTTP makes the calls; nil is a plain client.
	HTTP *http.Client
}

func (c *Client) http() *http.Client {
	if c.HTTP != nil {
		return c.HTTP
	}
	return http.DefaultClient
}

// filePath is the route for one file. Each segment is escaped by itself, so a
// name with a "#" or a "?" in it — an attachment's name is not ours to choose
// — arrives as the name it is.
func filePath(rel string) string {
	segs := strings.Split(rel, "/")
	for i, seg := range segs {
		segs[i] = url.PathEscape(seg)
	}
	return FilesPath + strings.Join(segs, "/")
}

func (c *Client) do(ctx context.Context, method, path string, query url.Values, body []byte, contentType string) (*http.Response, error) {
	target := c.BaseURL + path
	if len(query) > 0 {
		target += "?" + query.Encode()
	}
	var reader io.Reader
	if body != nil {
		reader = bytes.NewReader(body)
	}
	req, err := http.NewRequestWithContext(ctx, method, target, reader)
	if err != nil {
		return nil, err
	}
	if contentType != "" {
		req.Header.Set("Content-Type", contentType)
	}
	req.Header.Set(HeaderInstance, c.Self.ID)
	// A header carries ASCII; a hostname with anything else in it is sent
	// escaped and read back the same way.
	req.Header.Set(HeaderName, url.QueryEscape(c.Self.Name))
	res, err := c.http().Do(req)
	if err != nil {
		return nil, c.unreachable(err)
	}
	return res, nil
}

// unreachable says a call never got an answer, without the URL-and-verb
// wrapping net/http puts round the cause.
func (c *Client) unreachable(err error) error {
	var urlErr *url.Error
	if errors.As(err, &urlErr) {
		err = urlErr.Err
	}
	return fmt.Errorf("could not reach the Thought Mesh at %s: %v", c.BaseURL, err)
}

// failure turns a non-2xx answer into an error, reading the `{"error": …}`
// body every Thought Mesh route answers with.
func failure(res *http.Response) error {
	defer res.Body.Close()
	data, _ := io.ReadAll(io.LimitReader(res.Body, 4096))
	if res.StatusCode == http.StatusConflict {
		return cloud.ErrRevisionConflict
	}
	var body struct {
		Error string `json:"error"`
	}
	if json.Unmarshal(data, &body) == nil && body.Error != "" {
		return fmt.Errorf("the other Thought Mesh said: %s", body.Error)
	}
	return fmt.Errorf("the other Thought Mesh answered %s", res.Status)
}

func ok(res *http.Response) bool { return res.StatusCode >= 200 && res.StatusCode <= 299 }

// Tree asks the other server what it holds.
func (c *Client) Tree(ctx context.Context) (*Tree, error) {
	res, err := c.do(ctx, http.MethodGet, TreePath, nil, nil, "")
	if err != nil {
		return nil, err
	}
	if res.StatusCode == http.StatusNotFound || res.StatusCode == http.StatusMethodNotAllowed {
		res.Body.Close()
		return nil, fmt.Errorf("%s is not a Thought Mesh that can sync with another; "+
			"check the address, or update it", c.BaseURL)
	}
	if !ok(res) {
		return nil, failure(res)
	}
	defer res.Body.Close()
	var tree Tree
	if err := json.NewDecoder(res.Body).Decode(&tree); err != nil || tree.InstanceID == "" {
		return nil, fmt.Errorf("%s did not answer like a Thought Mesh", c.BaseURL)
	}
	if tree.Format != Format {
		return nil, ErrFormat
	}
	return &tree, nil
}

// Upload writes one file over there, conditionally on rev (see cloud.Remote).
func (c *Client) Upload(ctx context.Context, rel string, data []byte, rev string) (cloud.RemoteFile, error) {
	if data == nil {
		data = []byte{}
	}
	res, err := c.do(ctx, http.MethodPut, filePath(rel), url.Values{"rev": {rev}}, data,
		"application/octet-stream")
	if err != nil {
		return cloud.RemoteFile{}, err
	}
	if !ok(res) {
		return cloud.RemoteFile{}, failure(res)
	}
	defer res.Body.Close()
	var out cloud.RemoteFile
	if err := json.NewDecoder(res.Body).Decode(&out); err != nil {
		return cloud.RemoteFile{}, err
	}
	// Believe the bytes we sent over the echo of them: a hash that came back
	// different means what is over there is not what we hold.
	if sent := cloud.ContentHash(data); out.Hash != sent {
		return cloud.RemoteFile{}, errors.New("the other Thought Mesh stored something else than was sent")
	}
	return out, nil
}

// Download reads one file from over there.
func (c *Client) Download(ctx context.Context, rel string) ([]byte, error) {
	res, err := c.do(ctx, http.MethodGet, filePath(rel), nil, nil, "")
	if err != nil {
		return nil, err
	}
	if !ok(res) {
		return nil, failure(res)
	}
	defer res.Body.Close()
	data, err := io.ReadAll(io.LimitReader(res.Body, MaxFileBytes+1))
	if err != nil {
		return nil, c.unreachable(err)
	}
	if len(data) > MaxFileBytes {
		return nil, errors.New("that file is too large to sync")
	}
	return data, nil
}

// Delete removes one file over there, conditionally on rev.
func (c *Client) Delete(ctx context.Context, rel, rev string) error {
	res, err := c.do(ctx, http.MethodDelete, filePath(rel), url.Values{"rev": {rev}}, nil, "")
	if err != nil {
		return err
	}
	if !ok(res) {
		return failure(res)
	}
	res.Body.Close()
	return nil
}

// Report tells the other server what is parked here, and learns which
// versions it wants in order to show it.
func (c *Client) Report(ctx context.Context, rep Report) (*ReportReply, error) {
	if rep.Conflicts == nil {
		rep.Conflicts = []cloud.Conflict{}
	}
	if rep.Consumed == nil {
		rep.Consumed = []string{}
	}
	body, err := json.Marshal(rep)
	if err != nil {
		return nil, err
	}
	res, err := c.do(ctx, http.MethodPut, ConflictsPath, nil, body, "application/json")
	if err != nil {
		return nil, err
	}
	if !ok(res) {
		return nil, failure(res)
	}
	defer res.Body.Close()
	var reply ReportReply
	if err := json.NewDecoder(res.Body).Decode(&reply); err != nil {
		return nil, err
	}
	return &reply, nil
}

// PutBlob hands over one version of a contested file.
func (c *Client) PutBlob(ctx context.Context, hash string, data []byte) error {
	if data == nil {
		data = []byte{}
	}
	res, err := c.do(ctx, http.MethodPut, BlobsPath+url.PathEscape(hash), nil, data,
		"application/octet-stream")
	if err != nil {
		return err
	}
	if !ok(res) {
		return failure(res)
	}
	res.Body.Close()
	return nil
}

// remote is one run's view of the other server as the sync engine wants it:
// the listing taken at the top of the run, and the file calls.
type remote struct {
	client *Client
	name   string
	files  []cloud.RemoteFile
}

func (r *remote) Name() string { return displayName(r.name) }

func (r *remote) ListTree(context.Context) ([]cloud.RemoteFile, error) { return r.files, nil }

func (r *remote) UploadFile(ctx context.Context, rel string, data []byte, rev string) (cloud.RemoteFile, error) {
	return r.client.Upload(ctx, rel, data, rev)
}

func (r *remote) DownloadFile(ctx context.Context, rel string) ([]byte, error) {
	return r.client.Download(ctx, rel)
}

func (r *remote) DeleteFile(ctx context.Context, rel, rev string) error {
	return r.client.Delete(ctx, rel, rev)
}
